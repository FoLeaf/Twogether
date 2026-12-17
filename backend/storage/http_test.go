package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"twogether/storage/internal/cloud"
)

type testDrive struct {
	starts, finishes int
	failed           bool
}

func (*testDrive) Namespace() string           { return "test" }
func (*testDrive) Check(context.Context) error { return nil }
func (d *testDrive) Begin(context.Context, cloud.Object) (string, error) {
	d.starts++
	return "private-job", nil
}
func (*testDrive) Part(_ context.Context, o cloud.Object, n int) (cloud.Grant, error) {
	if o.Job != "private-job" || n < 1 {
		return cloud.Grant{}, errors.New("bad job")
	}
	return cloud.Grant{URL: "https://upload.example.test/part"}, nil
}
func (d *testDrive) Finish(context.Context, cloud.Object) (string, error) {
	d.finishes++
	return "private-remote", nil
}
func (*testDrive) Download(context.Context, cloud.Object) (cloud.Grant, error) {
	return cloud.Grant{URL: "https://read.example.test/item"}, nil
}
func (d *testDrive) Delete(context.Context, cloud.Object) error {
	if d.failed {
		return errors.New("unavailable")
	}
	return nil
}

func rig(t *testing.T) (*service, string) {
	t.Helper()
	dir := t.TempDir()
	db, err := openCatalog(dir, "test", make([]byte, 32))
	if err != nil {
		t.Fatal(err)
	}
	s := &service{db: db, drive: &testDrive{}, slots: make(chan struct{}, 16), quota: 2000,
		auth: func(_ context.Context, k string) (member, int) {
			if k == "bad" {
				return member{}, 401
			}
			space := "us"
			if k == "outsider" {
				space = "other"
			}
			return member{ID: k, Space: space}, 200
		}}
	t.Cleanup(func() { s.db.Close() })
	return s, dir
}
func request(t *testing.T, h http.Handler, who, verb, route string, body any, want int) map[string]any {
	t.Helper()
	data, _ := json.Marshal(body)
	r := httptest.NewRequest(verb, prefix+"/objects"+route, bytes.NewReader(data))
	r.Header.Set("Authorization", who)
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != want || w.Header().Get("Cache-Control") != "private, no-store" {
		t.Errorf("%s %s status=%d expected=%d", verb, route, w.Code, want)
	}
	if strings.Contains(w.Body.String(), "private-") {
		t.Error("provider data disclosed")
	}
	var a map[string]any
	if w.Body.Len() > 0 {
		if err := json.Unmarshal(w.Body.Bytes(), &a); err != nil {
			t.Error(err)
		}
	}
	return a
}
func payload(shared bool) map[string]any {
	md := strings.Repeat("ab", 16)
	return map[string]any{"bytes": 1000, "md5": md, "sha256": md + md, "partMD5": []string{md}, "mediaType": "image/jpeg", "shared": shared, "key": bytes.Repeat([]byte{7}, 32)}
}
func TestIsolationAndResume(t *testing.T) {
	s, dir := rig(t)
	h := s.router()
	request(t, h, "", "POST", "", payload(true), 401)
	request(t, h, "bad", "POST", "", payload(true), 401)
	id := request(t, h, "a", "POST", "", payload(true), 201)["id"].(string)
	p := "/" + id
	request(t, h, "b", "GET", p, nil, 404)
	request(t, h, "a", "POST", p+"/complete", nil, 409)
	request(t, h, "a", "POST", p+"/parts/2", nil, 400)
	var wg sync.WaitGroup
	for range 6 {
		wg.Go(func() { request(t, h, "a", "POST", p+"/parts/1", nil, 200) })
	}
	wg.Wait()
	if s.drive.(*testDrive).starts != 1 {
		t.Fatal("duplicate job")
	}
	s.db.Close()
	if _, e := openCatalog(dir, "other", make([]byte, 32)); e == nil {
		t.Fatal("wrong namespace")
	}
	if _, e := openCatalog(dir, "test", bytes.Repeat([]byte{2}, 32)); e == nil {
		t.Fatal("wrong key")
	}
	var err error
	s.db, err = openCatalog(dir, "test", make([]byte, 32))
	if err != nil {
		t.Fatal(err)
	}
	request(t, h, "a", "POST", p+"/parts/1", nil, 200)
	request(t, h, "b", "POST", p+"/complete", nil, 404)
	for range 2 {
		request(t, h, "a", "POST", p+"/complete", nil, 200)
	}
	if s.drive.(*testDrive).finishes != 1 {
		t.Fatal("duplicate commit")
	}
	request(t, h, "outsider", "POST", p+"/download", nil, 404)
	request(t, h, "b", "DELETE", p, nil, 404)
	a := request(t, h, "b", "POST", p+"/download", nil, 200)
	if a["key"] != "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=" {
		t.Error("decryption key")
	}
	r, _ := s.db.get(t.Context(), id)
	if bytes.Contains(r.Wrapped, bytes.Repeat([]byte{7}, 32)) {
		t.Error("clear key stored")
	}
	s.drive.(*testDrive).failed = true
	request(t, h, "a", "DELETE", p, nil, 503)
	request(t, h, "b", "POST", p+"/download", nil, 404)
	r, _ = s.db.get(t.Context(), id)
	if r.Wrapped != nil || r.State != "deleting" {
		t.Fatal("deletion must immediately deny access")
	}
	s.drive.(*testDrive).failed = false
	if err = s.sweep(t.Context()); err != nil {
		t.Fatal(err)
	}
	request(t, h, "a", "DELETE", p, nil, 204)
}
func TestQuotasExpiryAndPrivate(t *testing.T) {
	s, _ := rig(t)
	h := s.router()
	for _, k := range []string{"bytes", "mediaType", "key", "partMD5", "sha256", "md5"} {
		b := payload(false)
		delete(b, k)
		request(t, h, "a", "POST", "", b, 400)
	}
	b := payload(true)
	b["space"] = "x"
	request(t, h, "a", "POST", "", b, 400)
	id := request(t, h, "a", "POST", "", payload(false), 201)["id"].(string)
	p := "/" + id
	request(t, h, "a", "POST", p+"/parts/1", nil, 200)
	request(t, h, "a", "POST", p+"/complete", nil, 200)
	request(t, h, "b", "POST", p+"/download", nil, 404)
	request(t, h, "a", "POST", p+"/download", nil, 200)
	id2 := request(t, h, "b", "POST", "", payload(true), 201)["id"].(string)
	request(t, h, "b", "POST", "", payload(true), 429)
	if _, err := s.db.Exec("UPDATE objects SET created=? WHERE id=?", time.Now().Unix()-86401, id2); err != nil {
		t.Fatal(err)
	}
	request(t, h, "b", "GET", "/"+id2, nil, 410)
	if err := s.sweep(t.Context()); err != nil {
		t.Fatal(err)
	}
	request(t, h, "b", "POST", "", payload(true), 201)
}
func TestAuthentication(t *testing.T) {
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/collections/members/auth-refresh" || r.Method != "POST" {
			t.Error("bad endpoint")
		}
		switch r.Header.Get("Authorization") {
		case "member":
			fmt.Fprint(w, `{"record":{"id":"m","space":"s","collectionName":"members"}}`)
		case "blocked":
			fmt.Fprint(w, `{"record":{"id":"m","space":"s","collectionName":"members","mustChange":true}}`)
		case "other":
			fmt.Fprint(w, `{"record":{"id":"m","space":"s","collectionName":"users"}}`)
		case "invalid":
			w.WriteHeader(401)
		default:
			w.WriteHeader(500)
		}
	}))
	defer ts.Close()
	for token, status := range map[string]int{"member": 200, "blocked": 403, "other": 403, "invalid": 401, "error": 503} {
		if _, got := pocketbase(ts.URL)(t.Context(), token); got != status {
			t.Errorf("%s: %d", token, got)
		}
	}
}
func TestLivePocketBase(t *testing.T) {
	url := os.Getenv("COUPLE_TEST_URL")
	if !strings.HasPrefix(url, "http://127.0.0.1:") {
		t.Skip("requires local disposable PocketBase")
	}
	a := pocketbase(url)
	for key, want := range map[string]int{"READY": 200, "BLOCKED": 403, "OUTSIDER": 403} {
		if _, got := a(t.Context(), os.Getenv("COUPLE_TEST_"+key+"_TOKEN")); got != want {
			t.Fatalf("%s status %d expected %d", key, got, want)
		}
	}
}
