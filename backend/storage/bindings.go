package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"regexp"
	"strings"
	"time"
)

var bindingPattern = regexp.MustCompile("^(album|journals|messages|spaces|checklist)/[a-z0-9]{15}$")
var bridgeHTTP = &http.Client{Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
var errUnconfirmed = errors.New("record link unavailable")

func bridgeKey() string { return os.Getenv("MEDIA_BRIDGE_KEY") }

// Called from PocketBase over loopback only. Validate every newly supplied
// reference against its owner, space, record, actual kind and upload state.
func (s *service) validateRefs(w http.ResponseWriter, r *http.Request) {
	key := bridgeKey()
	if len(key) < 32 || subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Media-Bridge")), []byte(key)) != 1 {
		http.NotFound(w, r)
		return
	}
	var req struct {
		Owner, Space, Binding string
		Objects               map[string]string
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&req) != nil || !bindingPattern.MatchString(req.Binding) || len(req.Objects) < 1 || len(req.Objects) > 18 {
		problem(w, 400, "invalid_refs")
		return
	}
	sizes := make(map[string]int64)
	for id, kind := range req.Objects {
		a, e := s.db.get(r.Context(), id)
		if e != nil || a.Space != req.Space || a.Owner != req.Owner || a.State != "ready" || !a.Input.Shared || a.Input.Binding != req.Binding ||
			strings.SplitN(a.Input.MediaType, "/", 2)[0] != kind {
			problem(w, 403, "invalid_ref")
			return
		}
		sizes[id] = a.Input.Bytes - 28*int64(len(a.Input.Parts))
	}
	reply(w, 200, map[string]any{"valid": true, "sizes": sizes})
}

// A cached object ID alone must not outlive a recall or a removed attachment.
// A failed lookup never authorizes a download or causes a remote deletion.
func (s *service) linked(ctx context.Context, a item) (bool, error) {
	if a.Input.Binding == "" {
		return true, nil
	}
	key := bridgeKey()
	if len(key) < 32 || !bindingPattern.MatchString(a.Input.Binding) {
		return false, errUnconfirmed
	}
	b, _ := json.Marshal(map[string]string{"binding": a.Input.Binding, "space": a.Space, "object": a.ID})
	req, e := http.NewRequestWithContext(ctx, "POST", s.pb+"/api/internal/cloud-link", bytes.NewReader(b))
	if e != nil {
		return false, errUnconfirmed
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Media-Bridge", key)
	resp, e := bridgeHTTP.Do(req)
	if e != nil {
		return false, errUnconfirmed
	}
	defer resp.Body.Close()
	var result struct{ Linked *bool }
	if resp.StatusCode != 200 || json.NewDecoder(io.LimitReader(resp.Body, 1024)).Decode(&result) != nil || result.Linked == nil {
		return false, errUnconfirmed
	}
	return *result.Linked, nil
}

// Bounded rotating scan. A one-day grace period covers failed record writes
// and offline retries. Authorization checks apply immediately, even during grace.
func (s *service) sweepBindings(ctx context.Context) error {
	if len(bridgeKey()) < 32 {
		return nil
	}
	cursor := s.db.setting("binding_cursor")
	rows, e := s.db.QueryContext(ctx, `SELECT id FROM objects WHERE state='ready' AND id>? AND created<unixepoch()-86400
 AND json_extract(manifest,'$.binding') IS NOT NULL ORDER BY id LIMIT 48`, cursor)
	if e != nil {
		return e
	}
	var ids []string
	for rows.Next() {
		var id string
		if e := rows.Scan(&id); e != nil {
			rows.Close()
			return e
		}
		ids = append(ids, id)
	}
	rows.Close()
	if rows.Err() != nil {
		return rows.Err()
	}
	for _, id := range ids {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		lock := s.lock(id)
		lock.Lock()
		a, err := s.db.get(ctx, id)
		if err == nil && a.State == "ready" {
			var live bool
			live, err = s.linked(ctx, a)
			if err == nil && !live {
				err = s.remove(ctx, a)
			}
		}
		lock.Unlock()
		if err != nil {
			return err
		}
		cursor = id
	}
	if len(ids) < 48 {
		cursor = ""
	}
	_, e = s.db.ExecContext(ctx, "INSERT OR REPLACE INTO settings(k,v) VALUES('binding_cursor',?)", cursor)
	return e
}
