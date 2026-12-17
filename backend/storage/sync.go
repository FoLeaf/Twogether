package main

import (
	"context"
	"database/sql"
	"errors"
	"log"
	"time"
)

// Backfill old ready objects as well as newly committed ones. The installed
// pair alone is eligible; enrolling another account never shares media with it.
func (c *catalog) plan(now int64) error {
	_, err := c.Exec(`WITH pair AS (SELECT v FROM settings WHERE k IN ('preferred','secondary') AND v!='')
 INSERT OR IGNORE INTO sync_jobs(object_id,target,queued)
 SELECT o.id,p.v,? FROM objects o JOIN pair p ON o.provider<>p.v
 WHERE o.state='ready' AND o.provider IN (SELECT v FROM pair)
 AND NOT EXISTS(SELECT 1 FROM replicas r WHERE r.object_id=o.id AND r.namespace=p.v AND r.state='ready')
 AND NOT EXISTS(SELECT 1 FROM sync_jobs j WHERE j.object_id=o.id)
 ORDER BY o.created LIMIT 128`, now)
	if err != nil {
		return err
	}
	_, err = c.Exec(`DELETE FROM sync_jobs WHERE target NOT IN (SELECT v FROM settings WHERE k IN ('preferred','secondary'))
 OR EXISTS(SELECT 1 FROM replicas r WHERE r.object_id=sync_jobs.object_id AND r.namespace=sync_jobs.target AND r.state='ready')`)
	return err
}

func (s *service) syncOne(ctx context.Context, now int64) (bool, error) {
	var id, target, origin string
	var failures int
	err := s.db.QueryRowContext(ctx, `SELECT j.object_id,j.target,j.attempts,o.provider FROM sync_jobs j JOIN objects o ON o.id=j.object_id
 WHERE j.retry_at<=? AND o.state='ready' ORDER BY j.retry_at,j.queued,j.object_id LIMIT 1`, now).Scan(&id, &target, &failures, &origin)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if !s.db.status(target).usable(now) || s.db.status(origin).Light.failed() {
		_, err = s.db.Exec("UPDATE sync_jobs SET retry_at=? WHERE object_id=?", now+60, id)
		return true, err
	}
	start := time.Now()
	copyCtx, cancel := context.WithTimeout(ctx, 12*time.Minute+copyBudget(128<<20, s.replicaBytes))
	e := s.replicate(copyCtx, id, target)
	cancel()
	if ctx.Err() != nil {
		return false, ctx.Err()
	}
	var state string
	if err = s.db.QueryRow("SELECT state FROM objects WHERE id=?", id).Scan(&state); err != nil {
		return false, err
	}
	if state != "ready" {
		return true, nil
	}
	outcome := "ok"
	if e != nil {
		outcome = "copy_failed"
		delay := min(3600, 30<<min(7, failures))
		_, err = s.db.Exec("UPDATE sync_jobs SET attempts=attempts+1,retry_at=? WHERE object_id=?", time.Now().Unix()+int64(delay), id)
	} else {
		_, err = s.db.Exec("DELETE FROM sync_jobs WHERE object_id=?", id)
	}
	if err != nil {
		return false, err
	}
	return true, s.db.observe(target, "replication", outcome, time.Now().Unix(), time.Since(start).Milliseconds())
}
func (s *service) syncCycle(ctx context.Context) {
	now := time.Now().Unix()
	if e := s.db.plan(now); e != nil {
		log.Print("storage queue scan failed")
		return
	}
	for range 8 {
		if ctx.Err() != nil {
			return
		}
		found, e := s.syncOne(ctx, time.Now().Unix())
		if e != nil {
			if ctx.Err() == nil {
				log.Print("storage queue unavailable")
			}
			return
		}
		if !found {
			break
		}
	}
}
func (s *service) queueHealth(now int64) error {
	var stale int
	e := s.db.QueryRow("SELECT count(*) FROM sync_jobs WHERE attempts>=3 OR queued<?", now-1800).Scan(&stale)
	if e != nil {
		return e
	}
	return s.db.incident("", "replica_lag", stale > 0, now)
}
