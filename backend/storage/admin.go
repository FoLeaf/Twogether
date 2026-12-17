package main

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"log"
	"net/http"
	"sync"
	"time"

	"twogether/storage/internal/tianyi"
)

type accountInfo struct {
	Namespace string `json:"id"`
	Label     string `json:"label"`
	Active    bool   `json:"active"`
	Health    string `json:"health"`
	Issued    int64  `json:"issued"`
	Expires   int64  `json:"expires"`
	Renewed   int64  `json:"renewed"`
	Checked   int64  `json:"checked"`
	Count     int    `json:"copies"`
}

func (a *accounts) list(ctx context.Context) ([]accountInfo, error) {
	rows, e := a.db.QueryContext(ctx, `SELECT namespace,label,namespace=(SELECT v FROM settings WHERE k='active'),health,issued,expires,renewed,checked,
 (SELECT count(*) FROM replicas WHERE namespace=accounts.namespace AND state='ready') FROM accounts ORDER BY rowid`)
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	var result []accountInfo
	for rows.Next() {
		var i accountInfo
		if e = rows.Scan(&i.Namespace, &i.Label, &i.Active, &i.Health, &i.Issued, &i.Expires, &i.Renewed, &i.Checked, &i.Count); e != nil {
			return nil, e
		}
		result = append(result, i)
	}
	return result, rows.Err()
}

// Never mount this handler on the public TCP listener.
func (s *service) accountAdmin() http.Handler {
	var mu sync.Mutex
	var qr *tianyi.QR
	var id string
	var expiry time.Time
	mux := http.NewServeMux()
	mux.HandleFunc("GET /accounts/report", s.adminReport)
	mux.HandleFunc("POST /accounts/verify-renewal", func(w http.ResponseWriter, r *http.Request) {
		if !mu.TryLock() {
			problem(w, 409, "busy")
			return
		}
		defer mu.Unlock()
		s.renewalDrill(w, r)
	})
	mux.HandleFunc("GET /accounts/list", func(w http.ResponseWriter, r *http.Request) {
		a, e := s.accounts.list(r.Context())
		if e != nil {
			database(w)
			return
		}
		reply(w, 200, a)
	})
	mux.HandleFunc("POST /accounts/qr", func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		ctx, cancel := context.WithTimeout(r.Context(), 32*time.Second)
		defer cancel()
		challenge, png, e := tianyi.StartQR(ctx)
		if e != nil {
			log.Print(e)
			problem(w, 502, "login_unavailable")
			return
		}
		qr = challenge
		id = rand.Text()
		expiry = time.Now().Add(150 * time.Second)
		sessionID := id
		time.AfterFunc(150*time.Second, func() {
			mu.Lock()
			defer mu.Unlock()
			if id == sessionID {
				qr = nil
			}
		})
		reply(w, 200, map[string]any{"png": png, "id": id})
	})
	mux.HandleFunc("POST /accounts/{action}", func(w http.ResponseWriter, r *http.Request) {
		if !mu.TryLock() {
			problem(w, 409, "busy")
			return
		}
		defer mu.Unlock()
		var cmd struct {
			ID     string
			Object string
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 2048)).Decode(&cmd) != nil || cmd.ID == "" {
			problem(w, 400, "id_required")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 115*time.Second)
		defer cancel()
		switch r.PathValue("action") {
		case "poll", "cancel":
			if qr == nil || id != cmd.ID || time.Now().After(expiry) {
				problem(w, 410, "qr_expired")
				return
			}
			if r.PathValue("action") == "cancel" {
				qr = nil
				reply(w, 200, map[string]string{"state": "cancelled"})
				return
			}
			state, grant, e := qr.Poll(ctx)
			if e != nil {
				problem(w, 502, "login_unavailable")
				return
			}
			if state != "waiting" && state != "confirm" {
				qr = nil
			}
			if state != "authorized" {
				reply(w, 200, map[string]string{"state": state})
				return
			}
			ns, err := s.accounts.enroll(ctx, grant)
			if err != nil {
				log.Printf("account enrollment: %s", tianyi.Failure(err))
				problem(w, 502, "enrollment_failed")
				return
			}
			reply(w, 200, map[string]string{"state": "added", "id": ns})
			return
		case "switch":
			if s.accounts.activate(ctx, cmd.ID) != nil {
				problem(w, 409, "switch_failed")
				return
			}
		case "check":
			if s.accounts.check(ctx, cmd.ID) != nil {
				problem(w, 502, "check_failed")
				return
			}
		case "replicate":
			if s.replicate(ctx, cmd.Object, cmd.ID) != nil {
				problem(w, 502, "replica_failed")
				return
			}
		default:
			http.NotFound(w, r)
			return
		}
		reply(w, 200, map[string]string{"state": "ok"})
	})
	return mux
}
