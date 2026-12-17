package main

import (
	"context"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"twogether/storage/internal/cloud"
)

const prefix = "/api/storage/v1"

type member struct {
	ID         string `json:"id"`
	Space      string `json:"space"`
	MustChange bool   `json:"mustChange"`
	Collection string `json:"collectionName"`
}
type authenticator func(context.Context, string) (member, int)

func pocketbase(endpoint string) authenticator {
	client := &http.Client{Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	return func(ctx context.Context, token string) (member, int) {
		var res struct{ Record member }
		req, err := http.NewRequestWithContext(ctx, "POST", endpoint+"/api/collections/members/auth-refresh", nil)
		if err != nil {
			return member{}, 503
		}
		req.Header.Set("Authorization", token)
		r, err := client.Do(req)
		if err != nil {
			return member{}, 503
		}
		defer r.Body.Close()
		if r.StatusCode == 401 || r.StatusCode == 403 {
			return member{}, 401
		}
		if r.StatusCode != 200 || json.NewDecoder(io.LimitReader(r.Body, 64<<10)).Decode(&res) != nil {
			return member{}, 503
		}
		u := res.Record
		if u.Collection != "members" || u.ID == "" || u.Space == "" || u.MustChange {
			return member{}, 403
		}
		return u, 200
	}
}

type service struct {
	replicaBytes int64
	accounts     *accounts
	pb           string
	db           *catalog
	drive        cloud.Provider
	auth         authenticator
	quota        int64
	locks        [128]sync.RWMutex
	copyMu       sync.Mutex
	copiesMu     sync.Mutex
	copying      map[string]context.CancelFunc
	slots        chan struct{}
}

func (s *service) lock(id string) *sync.RWMutex {
	return &s.locks[(int(id[0])*31+int(id[1]))%len(s.locks)]
}
func reply(w http.ResponseWriter, status int, data any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if data != nil {
		_ = json.NewEncoder(w).Encode(data)
	}
}
func problem(w http.ResponseWriter, status int, code string) {
	reply(w, status, map[string]string{"error": code})
}
func upstream(w http.ResponseWriter, op string, err error) {
	log.Printf("provider operation=%s result=%v", op, err)
	problem(w, 502, "storage_unavailable")
}
func database(w http.ResponseWriter) { problem(w, 503, "catalog_unavailable") }

var objectID = regexp.MustCompile("^[0-9a-f]{32}$")
var mime = regexp.MustCompile("^((image/(jpeg|png|webp|gif|heic|heif|avif))|(video/(mp4|webm|quicktime|3gpp))|(audio/(aac|mpeg|mp4|ogg|wav|webm|3gpp)))$")

func digest(v string, length int) bool {
	_, err := hex.DecodeString(v)
	return err == nil && len(v) == length
}
const maxClearBytes = 128 << 20
const maxCipherBytes = maxClearBytes + ((maxClearBytes + cloud.PartSize - 29) / (cloud.PartSize - 28)) * 28

func (m *manifest) valid() bool {
	if m.Bytes <= 28 || m.Bytes > maxCipherBytes || !mime.MatchString(m.MediaType) || !digest(m.SHA256, 64) || !digest(m.MD5, 32) {
		return false
	}
	if n := (m.Bytes-1)/cloud.PartSize + 1; int64(len(m.Parts)) != n || m.Bytes-(n-1)*cloud.PartSize <= 28 {
		return false
	}
	m.SHA256 = strings.ToLower(m.SHA256)
	m.MD5 = strings.ToUpper(m.MD5)
	for i, h := range m.Parts {
		if !digest(h, 32) {
			return false
		}
		m.Parts[i] = strings.ToUpper(h)
	}
	return len(m.Parts) != 1 || m.MD5 == m.Parts[0]
}
func (s *service) router() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /internal/media/validate", s.validateRefs)
	mux.HandleFunc("GET "+prefix+"/ota/{version}", s.otaGrant)
	mux.HandleFunc("POST "+prefix+"/objects", s.protect(s.create))
	for _, path := range []string{"GET /objects/{id}", "POST /objects/{id}/parts/{number}", "POST /objects/{id}/complete", "POST /objects/{id}/download", "DELETE /objects/{id}"} {
		method, rest, _ := strings.Cut(path, " ")
		mux.HandleFunc(method+" "+prefix+rest, s.protect(s.handle))
	}
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		if s.db.PingContext(r.Context()) != nil {
			database(w)
			return
		}
		reply(w, 200, map[string]string{"status": "ok"})
	})
	return mux
}
func (s *service) protect(fn func(http.ResponseWriter, *http.Request, member)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "private, no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		token := strings.TrimSpace(r.Header.Get("Authorization"))
		if token == "" || len(token) > 4096 {
			problem(w, 401, "authentication_required")
			return
		}
		select {
		case s.slots <- struct{}{}:
			defer func() { <-s.slots }()
		default:
			problem(w, 429, "busy")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 32*time.Second)
		defer cancel()
		user, status := s.auth(ctx, token)
		if status != 200 {
			problem(w, status, "member_unavailable")
			return
		}
		fn(w, r.WithContext(ctx), user)
	}
}
func (s *service) create(w http.ResponseWriter, r *http.Request, u member) {
	var req struct {
		manifest
		Key []byte `json:"key"`
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192))
	dec.DisallowUnknownFields()
	if dec.Decode(&req) != nil || dec.Decode(new(any)) != io.EOF || !req.valid() || len(req.Key) != 32 {
		problem(w, 400, "invalid_manifest")
		return
	}
	if req.Binding != "" && (!bindingPattern.MatchString(req.Binding) || !req.Shared || len(bridgeKey()) < 32) {
		problem(w, 400, "invalid_binding")
		return
	}
	if s.accounts != nil && s.db.status(s.db.setting("active")).down() {
		problem(w, 503, "storage_unavailable")
		return
	}
	id, err := s.db.reserve(r.Context(), u, req.manifest, req.Key, s.quota)
	if errors.Is(err, errQuota) {
		problem(w, 429, "quota_exceeded")
		return
	}
	if err != nil {
		database(w)
		return
	}
	reply(w, 201, map[string]any{"id": id, "partSize": cloud.PartSize, "state": "new"})
}
func (s *service) handle(w http.ResponseWriter, r *http.Request, u member) {
	id := r.PathValue("id")
	missing := func() { problem(w, 404, "not_found") }
	if !objectID.MatchString(id) {
		missing()
		return
	}
	l := s.lock(id)
	read := r.Method == "GET" || strings.HasSuffix(r.URL.Path, "/download")
	if read {
		l.RLock()
		defer l.RUnlock()
	} else {
		l.Lock()
		defer l.Unlock()
	}
	ctx := r.Context()
	a, err := s.db.get(ctx, id)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		database(w)
		return
	}
	owner := u.ID == a.Owner

	if err != nil || u.Space != a.Space || (!owner && (!read || a.State != "ready" || !a.Input.Shared)) {
		missing()
		return
	}
	if r.Method == "DELETE" {
		if a.State == "ready" && a.Input.Binding != "" {
			linked, e := s.linked(ctx, a)
			if e != nil || linked {
				problem(w, 409, "record_still_linked")
				return
			}
		}
		if err = s.remove(ctx, a); err != nil {
			problem(w, 503, "delete_pending")
			return
		}
		reply(w, 204, nil)
		return
	}
	if a.State == "deleting" || a.State == "deleted" {
		missing()
		return
	}
	if a.State != "ready" && time.Now().Unix()-a.Created >= 86400 {
		problem(w, 410, "expired")
		return
	}
	drive := s.provider(a.Provider)
	if drive == nil {
		database(w)
		return
	}
	switch {
	case r.Method == "GET":
		reply(w, 200, map[string]any{"state": a.State, "manifest": a.Input, "partSize": cloud.PartSize})
	case r.PathValue("number") != "":
		n, e := strconv.Atoi(r.PathValue("number"))
		if e != nil || n < 1 || n > len(a.Input.Parts) {
			problem(w, 400, "invalid_part")
			return
		}
		if a.State == "new" {
			job, e := drive.Begin(ctx, a.Object)
			if e != nil {
				upstream(w, "begin", e)
				return
			}
			a.Object.Job = job
			if s.db.save(a, "pending") != nil {
				database(w)
				return
			}
			a.State = "pending"
		}
		if a.State != "pending" && a.State != "committing" {
			problem(w, 409, "already_finished")
			return
		}
		p, e := drive.Part(ctx, a.Object, n)
		if e != nil {
			upstream(w, "part", e)
			return
		}
		reply(w, 200, p)
	case strings.HasSuffix(r.URL.Path, "/complete"):
		if a.State == "new" {
			problem(w, 409, "missing_parts")
			return
		}
		if a.State != "ready" {
			if a.State == "pending" {
				if s.db.save(a, "committing") != nil {
					database(w)
					return
				}
				a.State = "committing"
			}
			remote, e := drive.Finish(ctx, a.Object)
			if e != nil {
				upstream(w, "finish", e)
				return
			}
			a.Object.Remote = remote
			if s.db.save(a, "ready") != nil {
				database(w)
				return
			}
		}
		reply(w, 200, map[string]string{"id": id, "state": "ready"})
	case strings.HasSuffix(r.URL.Path, "/download"):
		if a.State != "ready" {
			problem(w, 409, "not_ready")
			return
		}
		linked, lookupErr := s.linked(ctx, a)
		if lookupErr != nil {
			problem(w, 503, "record_unavailable")
			return
		}
		if !linked {
			missing()
			return
		}
		key, e := s.db.wrap.Open(nil, nil, a.Wrapped, associated(id, a.Space, a.Owner))
		if e != nil {
			database(w)
			return
		}
		g, e := s.downloadReplica(ctx, a)
		if e != nil {
			upstream(w, "download", e)
			return
		}
		reply(w, 200, map[string]any{"url": g.URL, "headers": g.Headers, "manifest": a.Input, "key": key, "partSize": cloud.PartSize})
	default:
		missing()
	}
}

func (s *service) remove(ctx context.Context, a item) error {
	if a.State == "deleted" {
		return nil
	}
	if a.State == "new" {
		return s.db.save(a, "deleted")
	}
	if a.State != "deleting" {
		if err := s.db.save(a, "deleting"); err != nil {
			return err
		}
		a.State = "deleting"
	}
	s.copiesMu.Lock()
	interrupt := s.copying[a.ID]
	if interrupt != nil {
		interrupt()
	}
	s.copiesMu.Unlock()
	if interrupt != nil {
		return errors.New("replica cancellation pending")
	}
	if err := s.deleteReplicas(ctx, a); err != nil {
		return err
	}
	return s.db.save(a, "deleted")
}

func (s *service) sweep(ctx context.Context) error {
	now := time.Now().Unix()
	rows, err := s.db.QueryContext(ctx, "SELECT id FROM objects WHERE state='deleting' OR (state IN ('new','pending','committing') AND created<=?) ORDER BY created LIMIT 32", now-86400)
	if err != nil {
		return err
	}
	var ids []string
	for rows.Next() {
		var id string
		if err = rows.Scan(&id); err != nil {
			rows.Close()
			return err
		}
		ids = append(ids, id)
	}
	rows.Close()
	if err = rows.Err(); err != nil {
		return err
	}
	for _, id := range ids {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		l := s.lock(id)
		l.Lock()
		a, e := s.db.get(ctx, id)
		if e == nil && a.State != "ready" && a.State != "deleted" {
			e = s.remove(ctx, a)
		}
		l.Unlock()
		if e != nil {
			log.Print("cleanup deferred")
		}
	}
	_, err = s.db.ExecContext(ctx, "DELETE FROM objects WHERE state='deleted' AND created<?", now-7*86400)
	if err != nil {
		return err
	}
	return s.sweepBindings(ctx)
}
