package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestOTAGrants(t *testing.T) {
	s, _ := rig(t)
	release := apkIdentity{21, 100, strings.Repeat("a", 64)}
	current := release
	pb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/couple/updates/latest" || r.Method != "GET" {
			t.Error("wrong PB endpoint")
		}
		if r.Header.Get("Authorization") != "member" {
			w.WriteHeader(403)
			return
		}
		if current.Code == 0 {
			w.WriteHeader(204)
			return
		}
		json.NewEncoder(w).Encode(current)
	}))
	defer pb.Close()
	s.pb = pb.URL
	private, public := s.publisher(), s.router()
	upload := fmt.Sprintf(`{"versionCode":21,"sizeBytes":100,"sha256":%q,"md5":%q,"partMD5":[%q]}`, release.SHA, release.SHA[:32], release.SHA[:32])
	stage := func(h http.Handler, path string, status int) {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("POST", path, strings.NewReader(upload)))
		if w.Code != status {
			t.Fatalf("stage %s got %d", path, w.Code)
		}
	}
	get := func(token string, code, want int) {
		req := httptest.NewRequest("GET", fmt.Sprintf("%s/ota/%d", prefix, code), nil)
		req.Header.Set("Authorization", token)
		w := httptest.NewRecorder()
		public.ServeHTTP(w, req)
		if w.Code != want || w.Header().Get("Cache-Control") != "private, no-store" {
			t.Fatalf("got %d expected %d", w.Code, want)
		}
		if bytes.Contains(w.Body.Bytes(), []byte("private-")) || strings.Contains(w.Body.String(), "member\"") {
			t.Fatal("provider internals leaked")
		}
		if want == 200 {
			var r struct {
				URL string
				SHA string `json:"sha256"`
			}
			if json.Unmarshal(w.Body.Bytes(), &r) != nil || r.SHA != current.SHA || r.URL != "https://read.example.test/item" {
				t.Fatal("grant mismatch")
			}
		}
	}
	stage(public, "/prepare", 404)
	get("", 21, 401)
	get("expired", 21, 403)
	get("member", 20, 404)
	get("member", 21, 503)
	stage(private, "/prepare", 200)
	get("member", 21, 503)
	stage(private, "/finish", 200)
	stage(private, "/finish", 200)
	get("member", 21, 200)
	current.Size++
	get("member", 21, 503)
	current = apkIdentity{}
	get("member", 21, 404)
	if s.drive.(*testDrive).finishes != 1 {
		t.Fatal("repeated commit")
	}
}
