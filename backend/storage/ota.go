package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"twogether/storage/internal/cloud"
)

// Only the signed APK's identity crosses the publication boundary. URLs expire
// and are returned only for the release currently offered to this PB member.
type apkIdentity struct {
	Code int64  `json:"versionCode"`
	Size int64  `json:"sizeBytes"`
	SHA  string `json:"sha256"`
}

func (a apkIdentity) valid() bool {
	return a.Code > 0 && a.Code <= 2100000000 && a.Size > 0 && a.Size <= 512<<20 && digest(a.SHA, 64) && a.SHA == strings.ToLower(a.SHA)
}

type apkState struct {
	Account  string
	Identity apkIdentity
	File     cloud.Object
}

func (s *service) apk(ctx context.Context, id apkIdentity) (apkState, error) {
	var raw string
	var record apkState
	if err := s.db.QueryRowContext(ctx, "SELECT v FROM settings WHERE k=?", "ota:"+id.SHA).Scan(&raw); err != nil {
		return record, err
	}
	if json.Unmarshal([]byte(raw), &record) != nil || record.Identity != id || record.File.Size != id.Size {
		return apkState{}, errors.New("APK identity mismatch")
	}
	return record, nil
}
func (s *service) saveAPK(record apkState) error {
	raw, err := json.Marshal(record)
	if err != nil {
		return err
	}
	_, err = s.db.Exec("INSERT INTO settings(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", "ota:"+record.Identity.SHA, string(raw))
	return err
}

func (s *service) otaGrant(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "private, no-store")
	token := strings.TrimSpace(r.Header.Get("Authorization"))
	if len(token) == 0 || len(token) > 4096 {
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
	// Reuse OTA-specific eligibility (including members who skipped pairing).
	req, err := http.NewRequestWithContext(ctx, "GET", s.pb+"/api/couple/updates/latest", nil)
	if err != nil {
		problem(w, 503, "check_unavailable")
		return
	}
	req.Header.Set("Authorization", token)
	client := http.Client{Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.Do(req)
	if err != nil {
		problem(w, 503, "check_unavailable")
		return
	}
	defer res.Body.Close()
	switch res.StatusCode {
	case 401, 403:
		problem(w, res.StatusCode, "member_unavailable")
		return
	case 204:
		problem(w, 404, "withdrawn")
		return
	case 200:
	default:
		problem(w, 503, "check_unavailable")
		return
	}
	var id apkIdentity
	if json.NewDecoder(io.LimitReader(res.Body, 32<<10)).Decode(&id) != nil || !id.valid() {
		problem(w, 503, "invalid_release")
		return
	}
	if strconv.FormatInt(id.Code, 10) != r.PathValue("version") {
		problem(w, 404, "withdrawn")
		return
	}
	record, err := s.apk(ctx, id)
	if err != nil || record.File.Remote == "" {
		problem(w, 503, "apk_not_staged")
		return
	}
	d := s.drive
	if record.Account != "" {
		d = s.provider(record.Account)
	}
	if d == nil {
		problem(w, 503, "account_unavailable")
		return
	}
	link, err := d.Download(ctx, record.File)
	if err != nil {
		upstream(w, "ota", err)
		return
	}
	reply(w, 200, struct {
		apkIdentity
		URL string `json:"url"`
	}{id, link.URL})
}

// Administrative upload grants are only reachable through a private Unix
// socket inside the 0700 service directory. No publication routes on TCP.
func (s *service) publisher() http.Handler {
	var mu sync.Mutex
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if r.Method != "POST" || (r.URL.Path != "/prepare" && r.URL.Path != "/finish" && r.URL.Path != "/read") {
			http.NotFound(w, r)
			return
		}
		var in struct {
			apkIdentity
			MD5   string   `json:"md5"`
			Parts []string `json:"partMD5"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&in) != nil || !in.valid() {
			problem(w, 400, "invalid_apk")
			return
		}
		mu.Lock()
		defer mu.Unlock()
		ctx, cancel := context.WithTimeout(r.Context(), 120*time.Second)
		defer cancel()
		record, err := s.apk(ctx, in.apkIdentity)
		if errors.Is(err, sql.ErrNoRows) && r.URL.Path == "/prepare" {
			if !digest(in.MD5, 32) || len(in.Parts) != int((in.Size-1)/cloud.PartSize)+1 {
				problem(w, 400, "invalid_parts")
				return
			}
			for i, h := range in.Parts {
				if !digest(h, 32) {
					problem(w, 400, "invalid_digest")
					return
				}
				in.Parts[i] = strings.ToUpper(h)
			}
			obj := cloud.Object{Name: "twogether-" + in.SHA + ".apk", Size: in.Size, MD5: strings.ToUpper(in.MD5), Parts: in.Parts}
			primary := s.provider("")
			obj.Job, err = primary.Begin(ctx, obj)
			if err != nil {
				upstream(w, "ota_begin", err)
				return
			}
			record = apkState{Account: primary.Namespace(), Identity: in.apkIdentity, File: obj}
			err = s.saveAPK(record)
		}
		if err != nil {
			problem(w, 409, "unknown_artifact")
			return
		}
		d := s.drive
		if record.Account != "" {
			d = s.provider(record.Account)
		}
		if d == nil {
			problem(w, 503, "account_unavailable")
			return
		}
		if record.File.Remote == "" {
			switch r.URL.Path {
			case "/prepare":
				grants := make([]cloud.Grant, 0, len(record.File.Parts))
				for n := range record.File.Parts {
					g, e := d.Part(ctx, record.File, n+1)
					if e != nil {
						upstream(w, "ota_part", e)
						return
					}
					grants = append(grants, g)
				}
				reply(w, 200, map[string]any{"parts": grants, "partSize": cloud.PartSize})
				return
			case "/finish":
				record.File.Remote, err = d.Finish(ctx, record.File)
				if err != nil {
					upstream(w, "ota_finish", err)
					return
				}
				record.File.Job = ""
				if s.saveAPK(record) != nil {
					database(w)
					return
				}
			default:
				problem(w, 409, "incomplete")
				return
			}
		}
		g, err := d.Download(ctx, record.File)
		if err != nil {
			upstream(w, "ota_verify", err)
			return
		}
		reply(w, 200, map[string]any{"url": g.URL, "sha256": in.SHA})
	})
}

func (s *service) servePublisher(dir string) (func(), error) {
	path := filepath.Join(dir, "publish.sock")
	if info, e := os.Lstat(path); e == nil {
		if info.Mode()&os.ModeSocket == 0 {
			return nil, errors.New("unexpected publish socket type")
		}
		if e = os.Remove(path); e != nil {
			return nil, e
		}
	}
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	admin := http.NewServeMux()
	admin.Handle("/", s.publisher())
	if s.accounts != nil {
		admin.Handle("/accounts/", s.accountAdmin())
	}
	srv := &http.Server{Handler: admin, ReadTimeout: 10 * time.Second, WriteTimeout: 130 * time.Second, IdleTimeout: 10 * time.Second}
	go srv.Serve(ln)
	return func() { _ = srv.Close() }, nil
}
