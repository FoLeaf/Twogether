package main

import (
	"testing"
	"time"
	"twogether/storage/internal/cloud"
)

func setupPair(t *testing.T) (*service, int64) {
	t.Helper()
	s, _ := rig(t)
	s.accounts = &accounts{db: s.db, active: "test", drives: map[string]cloud.Provider{"test": &readDrive{}, "b": &readDrive{}}}
	if _, e := s.db.Exec("INSERT INTO accounts(namespace,label) VALUES('b','b'); INSERT INTO settings VALUES('secondary','b')"); e != nil {
		t.Fatal(e)
	}
	return s, time.Now().Unix()
}
func sample(t *testing.T, s *service, ns, op, outcome string, now int64) {
	t.Helper()
	if err := s.db.observe(ns, op, outcome, now, 10); err != nil {
		t.Fatal(err)
	}
}
func healthy(t *testing.T, s *service, ns string, now int64) {
	sample(t, s, ns, "directory", "ok", now)
	sample(t, s, ns, "roundtrip", "ok", now)
}
func routeAt(t *testing.T, s *service, at int64, want string) {
	t.Helper()
	if e := s.accounts.route(at); e != nil {
		t.Fatal(e)
	}
	if s.accounts.active != want || s.db.setting("active") != want {
		t.Fatalf("expected %s got %s", want, s.accounts.active)
	}
}
func TestFailoverAndRepatriation(t *testing.T) {
	s, at := setupPair(t)
	healthy(t, s, "test", at)
	healthy(t, s, "b", at)
	sample(t, s, "test", "directory", "unavailable", at+1)
	sample(t, s, "test", "directory", "unavailable", at+2)
	routeAt(t, s, at+2, "test")
	for i := 3; i < 6; i++ {
		sample(t, s, "test", "directory", "unavailable", at+int64(i))
		routeAt(t, s, at+int64(i), "b")
	}
	id, e := s.db.reserve(t.Context(), member{ID: "a", Space: "us"}, manifest{Bytes: 100}, make([]byte, 32), 2000)
	if e != nil {
		t.Fatal(e)
	}
	a, e := s.db.get(t.Context(), id)
	if e != nil || a.Provider != "b" {
		t.Fatal("wrong failover placement")
	}
	for i := 10; i <= 30; i += 10 {
		sample(t, s, "test", "directory", "ok", at+int64(i))
	}
	routeAt(t, s, at+31, "b")
	healthy(t, s, "test", at+910)
	routeAt(t, s, at+910, "test")
	var n, closed int
	if err := s.db.QueryRow("SELECT count(*),sum(closed>0) FROM incidents").Scan(&n, &closed); err != nil || closed != 2 || n != 2 {
		t.Fatal("deduplication or resolution", err, n, closed)
	}
	a, _ = s.db.get(t.Context(), id)
	if a.Provider != "b" {
		t.Fatal("rebinding historical object")
	}
	report, e := s.db.report(t.Context())
	if e != nil || len(report.Month) < 4 {
		t.Fatal("report", e, report)
	}
}
func TestStaleStandbyAndWriteOutage(t *testing.T) {
	s, at := setupPair(t)
	healthy(t, s, "b", at-86400)
	sample(t, s, "test", "roundtrip", "reauthorize", at)
	sample(t, s, "test", "directory", "ok", at)
	routeAt(t, s, at, "test")
	request(t, s.router(), "a", "POST", "", payload(true), 503)
	healthy(t, s, "b", at+1)
	routeAt(t, s, at+1, "b")
	sample(t, s, "b", "directory", "reauthorize", at+2)
	routeAt(t, s, at+3, "b")
	if !s.db.status("test").down() {
		t.Fatal("directory probe cleared write incident")
	}
}
func TestPersistentSyncBacklog(t *testing.T) {
	s, now := setupPair(t)
	h := s.router()
	id := request(t, h, "a", "POST", "", payload(true), 201)["id"].(string)
	request(t, h, "a", "POST", "/"+id+"/parts/1", nil, 200)
	request(t, h, "a", "POST", "/"+id+"/complete", nil, 200)
	for range 2 {
		if e := s.db.plan(now); e != nil {
			t.Fatal(e)
		}
	}
	n := func(want int) {
		t.Helper()
		var count int
		if e := s.db.QueryRow("SELECT count(*) FROM sync_jobs").Scan(&count); e != nil || count != want {
			t.Fatal("wrong sync jobs", count, e)
		}
	}
	n(1)
	if ok, e := s.syncOne(t.Context(), now); !ok || e != nil {
		t.Fatal("offline standby", e)
	}
	n(1)
	healthy(t, s, "b", now+61)
	if _, e := s.db.Exec("INSERT INTO replicas(object_id,namespace,remote,state,verified) VALUES(?,'b','replica','ready',?)", id, now+61); e != nil {
		t.Fatal(e)
	}
	if e := s.db.plan(now + 61); e != nil {
		t.Fatal(e)
	}
	n(0)
	if _, e := s.db.Exec("DELETE FROM replicas WHERE namespace='b'"); e != nil {
		t.Fatal(e)
	}
	if e := s.db.plan(now + 62); e != nil {
		t.Fatal(e)
	}
	n(1)
	request(t, h, "a", "DELETE", "/"+id, nil, 204)
	n(0)
}
