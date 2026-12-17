package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"strings"
	"sync"
	"time"

	"twogether/storage/internal/cloud"
	"twogether/storage/internal/tianyi"
)

// An object's original placement is immutable. Changing the default only affects
// reservations created after the switch transaction. v1 rows stay addressable.
const accountsSchema = `
 CREATE TABLE accounts(
  namespace TEXT PRIMARY KEY, fingerprint TEXT, label TEXT NOT NULL,
  sealed BLOB, generation INTEGER NOT NULL DEFAULT 0,
  issued INTEGER NOT NULL DEFAULT 0,expires INTEGER NOT NULL DEFAULT 0,
  renewed INTEGER NOT NULL DEFAULT 0,checked INTEGER NOT NULL DEFAULT 0,
  health TEXT NOT NULL DEFAULT 'unknown');
 CREATE UNIQUE INDEX identity_once ON accounts(fingerprint) WHERE fingerprint IS NOT NULL;
 INSERT INTO accounts(namespace,label) SELECT v,'初始账号' FROM settings WHERE k='provider';
 INSERT INTO settings(k,v) SELECT 'active',v FROM settings WHERE k='provider';
 CREATE TABLE replicas(
  object_id TEXT NOT NULL REFERENCES objects(id) ON DELETE CASCADE,
  namespace TEXT NOT NULL REFERENCES accounts(namespace),
  remote TEXT NOT NULL DEFAULT '',job TEXT NOT NULL DEFAULT '',
  state TEXT NOT NULL CHECK(state IN ('new','pending','committing','ready','deleting')),
  verified INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY(object_id,namespace));
 CREATE INDEX replica_account ON replicas(namespace,state);
 INSERT INTO replicas(object_id,namespace,remote,job,state)
   SELECT id,provider,remote,job,state FROM objects WHERE state!='deleted';
 CREATE TRIGGER placement_insert AFTER INSERT ON objects WHEN NEW.state!='deleted' BEGIN
  INSERT INTO replicas(object_id,namespace,remote,job,state) VALUES(NEW.id,NEW.provider,NEW.remote,NEW.job,NEW.state);
 END;
 CREATE TRIGGER placement_update AFTER UPDATE OF state,remote,job ON objects BEGIN
  UPDATE replicas SET state='deleting' WHERE object_id=NEW.id AND NEW.state='deleting';
  UPDATE replicas SET remote=NEW.remote,job=NEW.job,state=NEW.state,
    verified=CASE WHEN NEW.state='ready' THEN unixepoch() ELSE verified END
    WHERE object_id=NEW.id AND namespace=NEW.provider AND NEW.state!='deleted';
  DELETE FROM replicas WHERE object_id=NEW.id AND NEW.state='deleted';
 END;
 PRAGMA user_version=2;`

func derive(master []byte, purpose string) []byte {
	h := hmac.New(sha256.New, master)
	h.Write([]byte("twogether-storage/v2/" + purpose))
	return h.Sum(nil)
}
func vaultCipher(key []byte) cipher.AEAD {
	block, _ := aes.NewCipher(derive(key, "grants"))
	a, _ := cipher.NewGCMWithRandomNonce(block)
	return a
}

type accounts struct {
	db     *catalog
	secret []byte
	mu     sync.RWMutex
	drives map[string]cloud.Provider
	active string
}

func (a *accounts) identity(name string) string {
	return fmt.Sprintf("%x", derive(a.secret, "account/"+strings.ToLower(strings.TrimSpace(name))))
}
func (a *accounts) get(ns string) cloud.Provider {
	a.mu.RLock()
	defer a.mu.RUnlock()
	if ns == "" {
		ns = a.active
	}
	return a.drives[ns]
}
func (s *service) provider(ns string) cloud.Provider {
	if s.accounts == nil {
		return s.drive
	}
	return s.accounts.get(ns)
}

func aad(ns string, gen int64) []byte { return []byte(fmt.Sprintf("%s:%d", ns, gen)) }
func (a *accounts) encrypt(ns string, gen int64, g tianyi.Grant) ([]byte, error) {
	if g.Access == "" || g.Refresh == "" {
		return nil, errors.New("incomplete authorization")
	}
	b, err := json.Marshal(g)
	if err != nil {
		return nil, err
	}
	return vaultCipher(a.secret).Seal(nil, nil, b, aad(ns, gen)), nil
}
func (a *accounts) open(ns string, gen int64, sealed []byte) (tianyi.Grant, error) {
	var grant tianyi.Grant
	raw, e := vaultCipher(a.secret).Open(nil, nil, sealed, aad(ns, gen))
	if e != nil || json.Unmarshal(raw, &grant) != nil || grant.Access == "" || grant.Refresh == "" {
		return grant, errors.New("invalid encrypted grant")
	}
	return grant, nil
}
func (a *accounts) saver(ns string, gen int64) tianyi.SaveGrant {
	// Called under the driver's session lock. A stale in-flight renewal cannot
	// replace a later QR login, even when the previous driver is still in use.
	return func(g tianyi.Grant) error {
		b, e := a.encrypt(ns, gen+1, g)
		if e != nil {
			return e
		}
		r, e := a.db.Exec("UPDATE accounts SET sealed=?,generation=generation+1,issued=?,expires=?,renewed=unixepoch() WHERE namespace=? AND generation=?", b, g.Issued, g.ExpiresAt, ns, gen)
		if e != nil {
			return e
		}
		if n, _ := r.RowsAffected(); n != 1 {
			return errors.New("superseded grant")
		}
		gen++
		return nil
	}
}

func loadAccounts(c *catalog, key []byte, legacy string) (*accounts, error) {
	a := &accounts{db: c, secret: key, drives: map[string]cloud.Provider{}}
	var initial string
	if err := c.QueryRow("SELECT v FROM settings WHERE k='provider'").Scan(&initial); err != nil {
		return nil, err
	}
	if err := c.QueryRow("SELECT v FROM settings WHERE k='active'").Scan(&a.active); err != nil {
		return nil, err
	}
	var gen int64
	if err := c.QueryRow("SELECT generation FROM accounts WHERE namespace=?", initial).Scan(&gen); err != nil {
		return nil, err
	}
	if gen == 0 {
		var g tianyi.Grant
		b, e := os.ReadFile(legacy)
		if e != nil || json.Unmarshal(b, &g) != nil {
			return nil, errors.New("initial authorization missing")
		}
		sealed, e := a.encrypt(initial, 1, g)
		if e != nil {
			return nil, e
		}
		if _, e = c.Exec("UPDATE accounts SET sealed=?,generation=1,issued=?,expires=? WHERE namespace=? AND generation=0", sealed, g.Issued, g.ExpiresAt, initial); e != nil {
			return nil, e
		}
	}
	rows, e := c.Query("SELECT namespace,generation,sealed FROM accounts")
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	for rows.Next() {
		var ns string
		var n int64
		var sealed []byte
		if err := rows.Scan(&ns, &n, &sealed); err != nil {
			return nil, err
		}
		g, err := a.open(ns, n, sealed)
		if err != nil {
			return nil, err
		}
		d := tianyi.New(strings.TrimPrefix(ns, "tianyi-personal:"), g, a.saver(ns, n))
		if ns != d.Namespace() {
			return nil, errors.New("unknown account type")
		}
		d.SetObserver(a.watch(ns))
		a.drives[ns] = d
	}
	if rows.Err() != nil || a.drives[a.active] == nil || a.drives[initial] == nil {
		return nil, errors.New("incomplete account registry")
	}
	if _, err := os.Stat(legacy); err == nil {
		// Migration is complete only after re-reading and decrypting the committed row.
		if err = os.Remove(legacy); err != nil {
			return nil, err
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	return a, nil
}

func masked(name string) string {
	v := []rune(name)
	if len(v) < 6 {
		return "天翼账号"
	}
	return string(v[:2]) + "••••" + string(v[len(v)-3:])
}
func (a *accounts) check(ctx context.Context, ns string) error {
	d, ok := a.get(ns).(*tianyi.Drive)
	if !ok {
		return errors.New("unsupported account")
	}
	ns = d.Namespace()
	p, err := d.Profile(ctx)
	if err == nil {
		err = d.Check(ctx)
	}
	if err != nil {
		a.db.Exec("UPDATE accounts SET health=? WHERE namespace=?", tianyi.Failure(err), ns)
		return err
	}
	fingerprint := a.identity(p.Account)
	r, e := a.db.Exec("UPDATE accounts SET fingerprint=?,label=?,health='ok',checked=unixepoch() WHERE namespace=? AND (fingerprint IS NULL OR fingerprint=?)", fingerprint, masked(p.Account), ns, fingerprint)
	if e != nil {
		return e
	}
	if n, _ := r.RowsAffected(); n != 1 {
		return errors.New("account identity mismatch")
	}
	return nil
}

func (a *accounts) activate(ctx context.Context, ns string) error {
	if ns == "" || a.get(ns) == nil {
		return errors.New("unknown account")
	}
	if err := a.check(ctx, ns); err != nil {
		return err
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if _, err := a.db.ExecContext(ctx, "UPDATE settings SET v=? WHERE k='active'", ns); err != nil {
		return err
	}
	a.active = ns
	return a.db.incident("", "failover", false, time.Now().Unix())
}

func (a *accounts) enroll(ctx context.Context, grant tianyi.Grant) (string, error) {
	d := tianyi.New("-11", grant, nil)
	profile, err := d.Profile(ctx)
	if err != nil {
		return "", err
	}
	fp := a.identity(profile.Account)
	var ns string
	err = a.db.QueryRowContext(ctx, "SELECT namespace FROM accounts WHERE fingerprint=?", fp).Scan(&ns)
	if errors.Is(err, sql.ErrNoRows) {
		folder, e := d.Provision(ctx, "Twogether-"+time.Now().UTC().Format("20060102-150405"))
		if e != nil {
			return "", e
		}
		ns = "tianyi-personal:" + folder
	} else if err != nil {
		return "", err
	}
	folder := strings.TrimPrefix(ns, "tianyi-personal:")
	d.Bind(folder, nil)
	if err = d.Check(ctx); err != nil {
		return "", err
	}
	if err = probeDrive(ctx, d); err != nil {
		return "", err
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	tx, err := a.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	var generation int64
	err = tx.QueryRow("SELECT generation FROM accounts WHERE namespace=?", ns).Scan(&generation)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return "", err
	}
	generation++
	sealed, e := a.encrypt(ns, generation, grant)
	if e != nil {
		return "", e
	}
	r, e := tx.Exec(`INSERT INTO accounts(namespace,fingerprint,label,sealed,generation,issued,expires,checked,health)
 VALUES(?,?,?,?,?,?,?,unixepoch(),'ok') ON CONFLICT(namespace) DO UPDATE SET
 sealed=excluded.sealed,generation=excluded.generation,issued=excluded.issued,expires=excluded.expires,renewed=0,checked=unixepoch(),health='ok'
 WHERE accounts.fingerprint=excluded.fingerprint`, ns, fp, masked(profile.Account), sealed, generation, grant.Issued, grant.ExpiresAt)
	if e != nil {
		return "", e
	}
	if n, _ := r.RowsAffected(); n != 1 {
		return "", errors.New("wrong account")
	}
	if err = tx.Commit(); err != nil {
		return "", err
	}
	d.Bind(folder, a.saver(ns, generation))
	d.SetObserver(a.watch(ns))
	a.drives[ns] = d
	now := time.Now().Unix()
	for _, k := range []string{"renew", "renew_check", "session"} {
		_ = a.db.incident(ns, k, false, now)
	}
	_, _ = a.db.Exec("DELETE FROM health WHERE namespace=?", ns)
	return ns, nil
}

func (a *accounts) watch(ns string) func(string, string, int64) {
	return func(op, outcome string, ms int64) {
		if e := a.db.observe(ns, op, outcome, time.Now().Unix(), ms); e != nil {
			log.Print("storage event not saved")
		}
	}
}
