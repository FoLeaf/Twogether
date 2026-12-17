package main

import (
	"context"
	"encoding/json"
	"log"
	"net/http"
	"time"
	"twogether/storage/internal/tianyi"
)

type metric struct {
	Account int    `json:"account"`
	Kind    string `json:"kind"`
	Total   int    `json:"total"`
	Passed  int    `json:"passed"`
	Last    int64  `json:"last"`
	P95     int64  `json:"p95ms"`
	MaxGap  int64  `json:"maxGapSeconds"`
}
type alert struct {
	ID      int    `json:"id"`
	Account int    `json:"account"`
	Kind    string `json:"kind"`
	Start   int64  `json:"opened"`
	End     int64  `json:"closed"`
}
type node struct {
	Number     int    `json:"account"`
	Role       string `json:"role"`
	Status     string `json:"status"`
	Checked    int64  `json:"checked"`
	Generation int    `json:"generation"`
	Expires    int64  `json:"expires"`
	Renewed    int64  `json:"renewed"`
}
type report struct {
	Now       int64    `json:"now"`
	Since     int64    `json:"since"`
	Tick      int64    `json:"heartbeat"`
	Stale     bool     `json:"stale"`
	Accounts  []node   `json:"accounts"`
	Events    []alert  `json:"incidents"`
	Day       []metric `json:"last24h"`
	Month     []metric `json:"last30d"`
	Pending   int      `json:"pending"`
	Ready     int      `json:"objects"`
	Protected int      `json:"protected"`
	Oldest    int64    `json:"oldestQueued"`
}

func (c *catalog) metrics(ctx context.Context, since int64) ([]metric, error) {
	rows, e := c.QueryContext(ctx, `WITH m AS (
 SELECT a.rowid AS account,op,outcome,at,ms,
 row_number() OVER (PARTITION BY namespace,op ORDER BY ms) AS rank_ms,
 count(*) OVER (PARTITION BY namespace,op) AS n,
 at-lag(at) OVER (PARTITION BY namespace,op ORDER BY at) AS gap
 FROM observations b JOIN accounts a USING(namespace) WHERE at>=?)
 SELECT account,op,count(*),sum(outcome='ok'),max(at),
 min(ms) FILTER (WHERE rank_ms*100>=95*n),coalesce(max(gap),0)
 FROM m GROUP BY account,op ORDER BY account,op`, since)
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	result := []metric{}
	for rows.Next() {
		var m metric
		if e = rows.Scan(&m.Account, &m.Kind, &m.Total, &m.Passed, &m.Last, &m.P95, &m.MaxGap); e != nil {
			return nil, e
		}
		result = append(result, m)
	}
	return result, rows.Err()
}
func (c *catalog) report(ctx context.Context) (report, error) {
	out := report{Now: time.Now().Unix(), Events: []alert{}}
	if e := c.QueryRowContext(ctx, `SELECT (SELECT v FROM settings WHERE k='monitor_start'),
 coalesce((SELECT v FROM settings WHERE k='monitor_tick'),0),
 (SELECT count(*) FROM sync_jobs),coalesce((SELECT min(queued) FROM sync_jobs),0),
 (SELECT count(*) FROM objects WHERE state='ready'),
 (SELECT count(*) FROM (SELECT object_id FROM replicas WHERE state='ready' GROUP BY object_id HAVING count(*)>=2))`).Scan(&out.Since, &out.Tick, &out.Pending, &out.Oldest, &out.Ready, &out.Protected); e != nil {
		return out, e
	}
	out.Stale = out.Now-out.Tick > 240
	rows, e := c.QueryContext(ctx, `SELECT rowid,CASE WHEN namespace=(SELECT v FROM settings WHERE k='active') THEN 'active'
 WHEN namespace=(SELECT v FROM settings WHERE k='preferred') THEN 'preferred'
 WHEN namespace=(SELECT v FROM settings WHERE k='secondary') THEN 'secondary' ELSE 'inactive' END,
 health,checked,generation,expires,renewed FROM accounts ORDER BY rowid`)
	if e != nil {
		return out, e
	}
	defer rows.Close()
	for rows.Next() {
		var n node
		if e = rows.Scan(&n.Number, &n.Role, &n.Status, &n.Checked, &n.Generation, &n.Expires, &n.Renewed); e != nil {
			return out, e
		}
		if n.Role != "inactive" && out.Now-n.Checked > 900 {
			out.Stale = true
		}
		out.Accounts = append(out.Accounts, n)
	}
	if rows.Err() != nil {
		return out, rows.Err()
	}
	events, e := c.QueryContext(ctx, `SELECT i.id,coalesce(a.rowid,0),i.kind,i.opened,i.closed
 FROM incidents i LEFT JOIN accounts a ON i.scope=a.namespace WHERE closed=0 OR closed>=? ORDER BY i.id`, out.Now-86400)
	if e != nil {
		return out, e
	}
	defer events.Close()
	for events.Next() {
		var i alert
		if e = events.Scan(&i.ID, &i.Account, &i.Kind, &i.Start, &i.End); e != nil {
			return out, e
		}
		out.Events = append(out.Events, i)
	}
	if events.Err() != nil {
		return out, events.Err()
	}
	if out.Day, e = c.metrics(ctx, out.Now-86400); e != nil {
		return out, e
	}
	out.Month, e = c.metrics(ctx, out.Now-30*86400)
	return out, e
}

func (s *service) adminReport(w http.ResponseWriter, r *http.Request) {
	data, e := s.db.report(r.Context())
	if e != nil {
		database(w)
		return
	}
	reply(w, 200, data)
}

// A manual drill has a separate series and a bounded retry after a failed attempt.
// Only a recently QR-enrolled preferred account can be selected.
func (s *service) renewalDrill(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Account, Generation int
		Issued              int64
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 512)).Decode(&in) != nil || in.Issued <= 0 {
		problem(w, 400, "expected_grant_required")
		return
	}
	var ns string
	e := s.db.QueryRow(`SELECT namespace FROM accounts WHERE rowid=? AND generation=? AND issued=?
 AND namespace=(SELECT v FROM settings WHERE k='preferred') AND namespace=(SELECT v FROM settings WHERE k='active')
 AND (SELECT count(*) FROM observations o WHERE o.namespace=accounts.namespace AND o.op='renew_check' AND o.at>unixepoch()-86400)<2
 AND NOT EXISTS(SELECT 1 FROM observations o WHERE o.namespace=accounts.namespace AND o.op='renew_check' AND (o.at>unixepoch()-120 OR (o.outcome='ok' AND o.at>unixepoch()-86400)))`, in.Account, in.Generation, in.Issued).Scan(&ns)
	if e != nil {
		problem(w, 409, "not_eligible")
		return
	}
	d, ok := s.provider(ns).(*tianyi.Drive)
	if !ok {
		problem(w, 409, "not_eligible")
		return
	}
	if err := d.VerifyRenewal(r.Context(), in.Issued); err != nil {
		log.Printf("renewal drill failed: %s", tianyi.Failure(err))
		problem(w, 502, "check_failed")
		return
	}
	if s.accounts.check(r.Context(), ns) != nil {
		problem(w, 502, "recheck_failed")
		return
	}
	reply(w, 200, map[string]string{"state": "verified"})
}
