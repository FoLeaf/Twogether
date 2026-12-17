package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite"
	"twogether/storage/internal/cloud"
)

type catalog struct {
	*sql.DB
	wrap cipher.AEAD
}
type item struct {
	ID, Space, Owner, Provider, State string
	Created                           int64
	Input                             manifest
	Object                            cloud.Object
	Wrapped                           []byte
}
type manifest struct {
	Binding   string   `json:"binding,omitempty"`
	Bytes     int64    `json:"bytes"`
	MediaType string   `json:"mediaType"`
	MD5       string   `json:"md5"`
	SHA256    string   `json:"sha256"`
	Parts     []string `json:"partMD5"`
	Shared    bool     `json:"shared"`
}

const schema = `
CREATE TABLE IF NOT EXISTS settings (k TEXT PRIMARY KEY,v TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS objects(
 id TEXT PRIMARY KEY,space TEXT NOT NULL,owner TEXT NOT NULL,provider TEXT NOT NULL,
 state TEXT NOT NULL CHECK(state IN ('new','pending','committing','ready','deleting','deleted')),
 created INTEGER NOT NULL, size INTEGER NOT NULL, manifest TEXT NOT NULL,
 wrapped BLOB, job TEXT NOT NULL DEFAULT '',remote TEXT NOT NULL DEFAULT '');
CREATE INDEX IF NOT EXISTS scoped ON objects(space,state,created);
CREATE INDEX IF NOT EXISTS cleanup ON objects(state,created);
PRAGMA user_version=1;`

func openCatalog(dir, provider string, key []byte) (*catalog, error) {
	if len(key) != 32 {
		return nil, errors.New("invalid wrapping key")
	}
	block, _ := aes.NewCipher(key)
	wrap, err := cipher.NewGCMWithRandomNonce(block)
	if err != nil {
		return nil, err
	}
	file := filepath.Join(dir, "catalog.db")
	if err = os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", file)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	ok := false
	defer func() {
		if !ok {
			db.Close()
		}
	}()
	if _, err = db.Exec("PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000; PRAGMA synchronous=FULL; PRAGMA journal_mode=WAL; PRAGMA secure_delete=ON"); err != nil {
		return nil, err
	}
	var version int
	if err = db.QueryRow("PRAGMA user_version").Scan(&version); err != nil || version > 3 {
		return nil, errors.New("unsupported catalog version")
	}
	tx, err := db.Begin()
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	if version == 0 {
		if _, err = tx.Exec(schema); err != nil {
			return nil, err
		}
	}
	for k, v := range map[string]string{"key": fmt.Sprintf("%x", sha256.Sum256(key)), "provider": provider} {
		if version == 0 {
			if _, err = tx.Exec("INSERT INTO settings VALUES(?,?)", k, v); err != nil {
				return nil, err
			}
		}
		var existing string
		if err = tx.QueryRow("SELECT v FROM settings WHERE k=?", k).Scan(&existing); err != nil || v != existing {
			return nil, errors.New("catalog identity mismatch: " + k)
		}
	}
	if version < 2 {
		if _, err = tx.Exec(accountsSchema); err != nil {
			return nil, err
		}
	}
	if version < 3 {
		if _, err = tx.Exec(monitorSchema); err != nil {
			return nil, err
		}
	}
	if err = tx.Commit(); err != nil {
		return nil, err
	}
	ok = true
	return &catalog{db, wrap}, nil
}
func (c *catalog) get(ctx context.Context, id string) (item, error) {
	var a item
	var raw string
	err := c.QueryRowContext(ctx, "SELECT id,space,owner,provider,state,created,manifest,wrapped,job,remote FROM objects WHERE id=?", id).Scan(&a.ID, &a.Space, &a.Owner, &a.Provider, &a.State, &a.Created, &raw, &a.Wrapped, &a.Object.Job, &a.Object.Remote)
	if err != nil {
		return a, err
	}
	if err = json.Unmarshal([]byte(raw), &a.Input); err != nil {
		return a, err
	}
	a.Object.Name = a.ID + ".bin"
	a.Object.MD5 = a.Input.MD5
	a.Object.Parts = a.Input.Parts
	a.Object.Size = a.Input.Bytes
	return a, nil
}
func associated(id, space, owner string) []byte { return []byte(id + ":" + space + ":" + owner) }

var errQuota = errors.New("storage quota")

func (c *catalog) reserve(ctx context.Context, u member, m manifest, key []byte, quota int64) (string, error) {
	var unique [16]byte
	rand.Read(unique[:])
	id := hex.EncodeToString(unique[:])
	wrapped := c.wrap.Seal(nil, nil, key, associated(id, u.Space, u.ID))
	raw, err := json.Marshal(m)
	if err != nil {
		return "", err
	}
	now := time.Now().Unix()
	result, err := c.ExecContext(ctx, `INSERT INTO objects(id,space,owner,provider,state,created,size,manifest,wrapped)
 SELECT ?,?,?,(SELECT v FROM settings WHERE k='active'),'new',?,?,?,?
 WHERE (SELECT coalesce(sum(size),0) FROM objects WHERE state!='deleted')+?<=?
 AND (SELECT count(*) FROM objects WHERE owner=? AND state IN ('new','pending','committing'))<24
 AND (SELECT count(*) FROM objects WHERE space=? AND created>?)<500`, id, u.Space, u.ID, now, m.Bytes, string(raw), wrapped, m.Bytes, quota, u.ID, u.Space, now-86400)
	if err != nil {
		return "", err
	}
	if n, _ := result.RowsAffected(); n != 1 {
		return "", errQuota
	}
	return id, nil
}
func (c *catalog) save(a item, state string) error {
	// Persist the result even if the client disconnects during a cloud call.
	if state == "deleted" || state == "deleting" {
		a.Wrapped = nil
	}
	if state == "ready" || state == "deleted" {
		a.Object.Job = ""
	}
	if state == "deleted" {
		a.Object.Remote = ""
	}
	r, err := c.Exec("UPDATE objects SET state=?,wrapped=?,job=?,remote=? WHERE id=? AND state=?", state, a.Wrapped, a.Object.Job, a.Object.Remote, a.ID, a.State)
	if err != nil {
		return err
	}
	if n, _ := r.RowsAffected(); n != 1 {
		return errors.New("concurrent transition")
	}
	return nil
}
