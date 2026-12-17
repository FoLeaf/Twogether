package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"twogether/storage/internal/cloud"
	"twogether/storage/internal/tianyi"
)

func TestMigrateV1AndRestart(t *testing.T) {
	dir := t.TempDir()
	key := bytes.Repeat([]byte{3}, 32)
	ns := "tianyi-personal:123"
	db, e := sql.Open("sqlite", filepath.Join(dir, "catalog.db"))
	if e != nil {
		t.Fatal(e)
	}
	if _, e = db.Exec(schema); e != nil {
		t.Fatal(e)
	}
	if _, e = db.Exec("INSERT INTO settings VALUES ('provider',?),('key',?)", ns, fmt.Sprintf("%x", sha256.Sum256(key))); e != nil {
		t.Fatal(e)
	}
	if _, e = db.Exec("INSERT INTO objects VALUES ('old','s','a',?,'ready',0,1,'{}',NULL,'','original')", ns); e != nil {
		t.Fatal(e)
	}
	db.Close()
	f := filepath.Join(dir, "drive.json")
	b := []byte(`{"access_token":"fake-credential-one","refresh_token":"fake-credential-two"}`)
	if e = os.WriteFile(f, b, 0600); e != nil {
		t.Fatal(e)
	}
	c, e := openCatalog(dir, ns, key)
	if e != nil {
		t.Fatal(e)
	}
	reg, e := loadAccounts(c, key, f)
	if e != nil {
		t.Fatal(e)
	}
	if _, e = os.Stat(f); !os.IsNotExist(e) {
		t.Error("legacy plaintext left behind")
	}
	var sealed []byte
	if e = c.QueryRow("SELECT sealed FROM accounts").Scan(&sealed); e != nil || bytes.Contains(sealed, []byte("fake-credential")) {
		t.Fatal("plaintext in vault")
	}
	if _, e = reg.open("wrong", 1, sealed); e == nil {
		t.Error("wrong AAD accepted")
	}
	if _, e = reg.open(ns, 2, sealed); e == nil {
		t.Error("incorrect generation accepted")
	}
	if _, e = c.Exec("INSERT INTO accounts(namespace,label,generation,sealed) VALUES('tianyi-personal:456','second',1,?)", sealed); e != nil {
		t.Fatal(e)
	}
	second := "tianyi-personal:456"
	g := tianyi.Grant{Access: "fake-next", Refresh: "fake-renew"}
	store := reg.saver(second, 1)
	if e = store(g); e != nil {
		t.Fatal(e)
	}
	if e = reg.saver(second, 1)(g); e == nil {
		t.Fatal("stale writer accepted")
	}
	if _, e = c.Exec("UPDATE settings SET v=? WHERE k='active'", second); e != nil {
		t.Fatal(e)
	}
	c.Close()
	c, e = openCatalog(dir, ns, key)
	if e != nil {
		t.Fatal(e)
	}
	defer c.Close()
	reg, e = loadAccounts(c, key, f)
	if e != nil || reg.active != second {
		t.Fatal("active selection lost", e)
	}
	var original string
	if e = c.QueryRow("SELECT remote FROM replicas WHERE namespace=? AND object_id='old'", ns).Scan(&original); e != nil || original != "original" {
		t.Fatal("v1 replica lost")
	}
	id, e := c.reserve(t.Context(), member{ID: "a", Space: "s"}, manifest{Bytes: 100}, key, 2000)
	if e != nil {
		t.Fatal(e)
	}
	obj, e := c.get(t.Context(), id)
	if e != nil || obj.Provider != second {
		t.Fatal("new write not pinned to switched account")
	}

}

type readDrive struct {
	testDrive
	fail           bool
	reads, removes int
}

func (d *readDrive) Download(context.Context, cloud.Object) (cloud.Grant, error) {
	d.reads++
	if d.fail {
		return cloud.Grant{}, errors.New("offline")
	}
	return cloud.Grant{URL: "https://read.example.test/replica"}, nil
}
func (d *readDrive) Delete(context.Context, cloud.Object) error { d.removes++; return nil }
func TestFallbackAndAllReplicaDeletion(t *testing.T) {
	s, _ := rig(t)
	primary, backup := &readDrive{fail: true}, &readDrive{}
	s.accounts = &accounts{db: s.db, active: "test", drives: map[string]cloud.Provider{"test": primary, "other": backup}}
	h := s.router()
	id := request(t, h, "a", "POST", "", payload(true), 201)["id"].(string)
	p := "/" + id
	request(t, h, "a", "POST", p+"/parts/1", nil, 200)
	request(t, h, "a", "POST", p+"/complete", nil, 200)
	if _, e := s.db.Exec("INSERT INTO accounts(namespace,label) VALUES('other','other')"); e != nil {
		t.Fatal(e)
	}
	if _, e := s.db.Exec("INSERT INTO replicas(object_id,namespace,state,remote) VALUES(?,'other','ready','secondary')", id); e != nil {
		t.Fatal(e)
	}
	request(t, h, "b", "POST", p+"/download", nil, 200)
	if primary.reads != 1 || backup.reads != 1 {
		t.Fatal("fallback not attempted")
	}
	request(t, h, "a", "DELETE", p, nil, 204)
	if primary.removes != 1 || backup.removes != 1 {
		t.Fatal("stale replica")
	}
	request(t, h, "b", "POST", p+"/download", nil, 404)
}
func TestAccountEndpointsArePrivate(t *testing.T) {
	s, _ := rig(t)
	for _, path := range []string{"/accounts/list", "/accounts/qr", prefix + "/accounts/list"} {
		w := httptest.NewRecorder()
		s.router().ServeHTTP(w, httptest.NewRequest(http.MethodGet, path, nil))
		if w.Code != 404 {
			t.Error("public admin route")
		}
	}
}
