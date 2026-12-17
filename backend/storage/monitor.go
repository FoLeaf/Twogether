package main

import (
	"context"
	"database/sql"
	"errors"
	"log"
	"sync"
	"time"

	"twogether/storage/internal/tianyi"
)

// Track availability per operation. A successful directory read cannot close
// an unresolved write incident or count as a successful token rotation.
const monitorSchema = `
CREATE TABLE observations(
 id INTEGER PRIMARY KEY, at INTEGER NOT NULL, namespace TEXT NOT NULL,
 op TEXT NOT NULL, outcome TEXT NOT NULL, ms INTEGER NOT NULL);
CREATE INDEX observation_window ON observations(at,namespace,op);
CREATE TABLE health(
 namespace TEXT NOT NULL, op TEXT NOT NULL, attempted INTEGER NOT NULL,
 last_ok INTEGER NOT NULL, failures INTEGER NOT NULL, successes INTEGER NOT NULL,
 outcome TEXT NOT NULL,PRIMARY KEY(namespace,op));
CREATE TABLE incidents(
 id INTEGER PRIMARY KEY, scope TEXT NOT NULL,kind TEXT NOT NULL,
 opened INTEGER NOT NULL, closed INTEGER NOT NULL DEFAULT 0);
CREATE UNIQUE INDEX one_incident ON incidents(scope,kind) WHERE closed=0;
CREATE TABLE sync_jobs(
 object_id TEXT PRIMARY KEY REFERENCES objects(id) ON DELETE CASCADE,
 target TEXT NOT NULL REFERENCES accounts(namespace),queued INTEGER NOT NULL,
 attempts INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0);
CREATE INDEX sync_due ON sync_jobs(retry_at,queued);
CREATE TRIGGER cancel_sync AFTER UPDATE OF state ON objects WHEN NEW.state IN ('deleting','deleted')
 BEGIN DELETE FROM sync_jobs WHERE object_id=NEW.id; END;
INSERT INTO settings SELECT 'preferred',v FROM settings WHERE k='active';
INSERT INTO settings VALUES('switched','0'),('monitor_start',unixepoch());
INSERT INTO settings SELECT 'secondary',namespace FROM accounts WHERE namespace!=(SELECT v FROM settings WHERE k='active')
 AND (SELECT count(*) FROM accounts)=2;
PRAGMA user_version=3;`

const (
	lightInterval   = 300
	fullInterval    = 6 * 3600
	switchBackAfter = 15 * 60
	retention       = 90 * 86400
)

func (c *catalog) setting(key string) string {
	var v string
	_ = c.QueryRow("SELECT v FROM settings WHERE k=?", key).Scan(&v)
	return v
}
func (c *catalog) incident(scope, kind string, bad bool, now int64) error {
	var r sql.Result
	var err error
	status := "resolved"
	if bad {
		status = "open"
		r, err = c.Exec("INSERT OR IGNORE INTO incidents(scope,kind,opened) VALUES(?,?,?)", scope, kind, now)
	} else {
		r, err = c.Exec("UPDATE incidents SET closed=? WHERE scope=? AND kind=? AND closed=0", now, scope, kind)
	}
	if err == nil {
		if n, _ := r.RowsAffected(); n > 0 {
			log.Printf("storage incident=%s kind=%s", status, kind)
		}
	}
	return err
}

type signalState struct {
	Attempted int64  `json:"attempted"`
	OK        int64  `json:"lastOK"`
	Failures  int    `json:"failures"`
	Successes int    `json:"successes"`
	Outcome   string `json:"outcome"`
}

func (c *catalog) signal(ns, op string) signalState {
	var h signalState
	_ = c.QueryRow("SELECT attempted,last_ok,failures,successes,outcome FROM health WHERE namespace=? AND op=?", ns, op).Scan(&h.Attempted, &h.OK, &h.Failures, &h.Successes, &h.Outcome)
	return h
}
func (c *catalog) observe(ns, op, outcome string, at, ms int64) error {
	tx, e := c.Begin()
	if e != nil {
		return e
	}
	defer tx.Rollback()
	if _, e = tx.Exec("INSERT INTO observations(at,namespace,op,outcome,ms) VALUES(?,?,?,?,?)", at, ns, op, outcome, ms); e != nil {
		return e
	}
	ok := outcome == "ok"
	_, e = tx.Exec(`INSERT INTO health(namespace,op,attempted,last_ok,failures,successes,outcome)
 VALUES(?,?,?,CASE WHEN ? THEN ? ELSE 0 END, NOT ?,?,?)
 ON CONFLICT(namespace,op) DO UPDATE SET attempted=excluded.attempted,
 last_ok=CASE WHEN excluded.successes=1 THEN excluded.last_ok ELSE last_ok END,
 failures=CASE WHEN excluded.successes=1 THEN 0 ELSE failures+1 END,
 successes=CASE WHEN excluded.failures=1 THEN 0 ELSE successes+1 END,
 outcome=excluded.outcome`, ns, op, at, ok, at, ok, ok, outcome)
	if e != nil {
		return e
	}
	if e = tx.Commit(); e != nil {
		return e
	}
	st := c.signal(ns, op)
	if op == "renew" && ok {
		if e := c.incident(ns, "renew_check", false, at); e != nil {
			return e
		}
	}
	if op == "renew_check" && ok {
		if e := c.incident(ns, "renew", false, at); e != nil {
			return e
		}
	}
	if ok || st.Failures >= 3 || op == "renew" || op == "renew_check" || outcome == "reauthorize" || outcome == "persist_failed" {
		return c.incident(ns, op, !ok, at)
	}
	return nil
}

func (h signalState) failed() bool {
	return h.Failures >= 3 || h.Outcome == "reauthorize" || h.Outcome == "persist_failed"
}

type availability struct{ Light, Write signalState }

func (c *catalog) status(ns string) availability {
	return availability{c.signal(ns, "directory"), c.signal(ns, "roundtrip")}
}
func (v availability) down() bool { return v.Light.failed() || v.Write.failed() }
func (v availability) usable(now int64) bool {
	return v.Light.Successes >= 1 && v.Write.Successes >= 1 && now-v.Light.OK <= 2*lightInterval && now-v.Write.OK <= fullInterval+600
}

// Both routes must have been observed; never choose an unverified or stale backup.
func (a *accounts) route(now int64) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	db := a.db
	first, second := db.setting("preferred"), db.setting("secondary")
	current := a.active
	if current == "" || first == "" {
		return errors.New("missing route")
	}
	other := first
	if current == first {
		other = second
	}
	activeStatus, backup := db.status(current), db.status(other)
	if err := db.incident("", "no_write_route", activeStatus.down() && !backup.usable(now), now); err != nil {
		return err
	}
	if err := db.incident("", "no_standby", second == "", now); err != nil {
		return err
	}
	var last int64
	if e := db.QueryRow("SELECT CAST(v AS INTEGER) FROM settings WHERE k='switched'").Scan(&last); e != nil {
		return e
	}
	restore := current != first && backup.Light.Successes >= 3 && now-last >= switchBackAfter
	if (activeStatus.down() || restore) && other != "" && backup.usable(now) && a.drives[other] != nil {
		if _, e := db.Exec("UPDATE settings SET v=CASE k WHEN 'active' THEN ? ELSE ? END WHERE k IN ('active','switched')", other, now); e != nil {
			return e
		}
		a.active = other
		log.Printf("storage route changed; serving_preferred=%t", other == first)
	}
	return db.incident("", "failover", a.active != first, now)
}

func due(h signalState, now, interval int64) bool {
	if h.Failures > 0 {
		interval = 300
		if h.Failures < 3 && h.Outcome != "reauthorize" {
			interval = 60
		}
	}
	return h.Attempted == 0 || now-h.Attempted >= interval
}
func (s *service) inspectAccount(ctx context.Context, ns string) {
	d := s.provider(ns)
	if d == nil {
		return
	}
	now := time.Now().Unix()
	prev := s.db.status(ns)
	var expires, issued, renewed int64
	if e := s.db.QueryRowContext(ctx, "SELECT expires,issued,renewed FROM accounts WHERE namespace=?", ns).Scan(&expires, &issued, &renewed); e != nil {
		return
	}
	// Do not rely on a five-minute poll coinciding with a five-minute renewal window.
	window := expires > 0 && expires-now <= min(int64(300), max(int64(1), (expires-issued)/10))
	light := due(prev.Light, now, lightInterval) || (window && now-prev.Light.Attempted >= 30)
	if light {
		start := time.Now()
		check, cancel := context.WithTimeout(ctx, 35*time.Second)
		err := s.accounts.check(check, ns)
		cancel()
		if ctx.Err() != nil {
			return
		}
		result := "ok"
		if err != nil {
			result = tianyi.Failure(err)
		}
		if e := s.db.observe(ns, "directory", result, start.Unix(), time.Since(start).Milliseconds()); e != nil {
			log.Print("directory telemetry unavailable")
		}
		if err != nil {
			return
		}
	} else if prev.Light.Failures > 0 {
		return
	}
	// Recovery requires a fresh end-to-end check even if the previous one is recent.
	// Verify each persisted rotation with an end-to-end write, including after restart.
	if (light && prev.Light.Failures > 0) || due(prev.Write, now, fullInterval) || (renewed > prev.Write.Attempted && prev.Light.Failures == 0) {
		start := time.Now()
		check, cancel := context.WithTimeout(ctx, 75*time.Second)
		err := probeDrive(check, d)
		cancel()
		if ctx.Err() != nil {
			return
		}
		result := "ok"
		if err != nil {
			result = tianyi.Failure(err)
		}
		if e := s.db.observe(ns, "roundtrip", result, start.Unix(), time.Since(start).Milliseconds()); e != nil {
			log.Print("roundtrip telemetry unavailable")
		}
	}
}
func (s *service) monitorCycle(ctx context.Context) {
	var group sync.WaitGroup
	for _, ns := range []string{s.db.setting("preferred"), s.db.setting("secondary")} {
		if ns != "" {
			group.Go(func() { s.inspectAccount(ctx, ns) })
		}
	}
	group.Wait()
	if ctx.Err() != nil {
		return
	}
	now := time.Now().Unix()
	if e := s.accounts.route(now); e != nil {
		log.Print("route check failed")
		return
	}
	if e := s.queueHealth(now); e != nil {
		log.Print("queue status failed")
	}
	if _, e := s.db.Exec("INSERT OR REPLACE INTO settings(k,v) VALUES('monitor_tick',?)", now); e != nil {
		log.Print("monitor heartbeat unavailable")
	}
	if _, e := s.db.Exec("DELETE FROM observations WHERE at<?", now-retention); e != nil {
		log.Print("monitor retention failed")
	}
	_, _ = s.db.Exec("DELETE FROM incidents WHERE closed>0 AND closed<?", now-retention)
}

func periodic(ctx context.Context, interval time.Duration, fn func(context.Context)) {
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for ctx.Err() == nil {
		fn(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}
func (s *service) workers(ctx context.Context, done chan struct{}) {
	defer close(done)
	var g sync.WaitGroup
	g.Go(func() { periodic(ctx, 30*time.Second, s.monitorCycle) })
	g.Go(func() { periodic(ctx, 15*time.Second, s.syncCycle) })
	g.Go(func() {
		periodic(ctx, 5*time.Minute, func(ctx context.Context) {
			check, cancel := context.WithTimeout(ctx, 90*time.Second)
			defer cancel()
			if e := s.sweep(check); e != nil && ctx.Err() == nil {
				log.Print("maintenance deferred")
			}
		})
	})
	g.Wait()
}
