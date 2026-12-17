package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestRecordBoundMedia(t *testing.T) {
	key := strings.Repeat("q", 32)
	t.Setenv("MEDIA_BRIDGE_KEY", key)
	s, _ := rig(t)
	var linked, offline bool
	pb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/internal/cloud-link" || r.Header.Get("X-Media-Bridge") != key {
			w.WriteHeader(403)
			return
		}
		if offline {
			w.WriteHeader(503)
			return
		}
		fmt.Fprintf(w, `{"linked":%t}`, linked)
	}))
	defer pb.Close()
	s.pb = pb.URL
	h := s.router()
	m := payload(true)
	m["binding"] = "unrelated/abc"
	request(t, h, "a", "POST", "", m, 400)
	m["binding"] = "album/abcdefghijklmno"
	id := request(t, h, "a", "POST", "", m, 201)["id"].(string)
	path := "/" + id
	request(t, h, "a", "POST", path+"/parts/1", nil, 200)
	request(t, h, "a", "POST", path+"/complete", nil, 200)
	validate := func(secret, owner, space, mime, binding string, want int) {
		t.Helper()
		body, _ := json.Marshal(map[string]any{"owner": owner, "space": space, "binding": binding, "objects": map[string]string{id: mime}})
		r := httptest.NewRequest("POST", "/internal/media/validate", strings.NewReader(string(body)))
		r.Header.Set("X-Media-Bridge", secret)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != want {
			t.Errorf("got %d wanted %d", w.Code, want)
		}
	}
	validate("", "a", "us", "image", "album/abcdefghijklmno", 404)
	validate(key, "a", "us", "image", "album/abcdefghijklmno", 200)
	validate(key, "b", "us", "image", "album/abcdefghijklmno", 403)
	validate(key, "a", "other", "image", "album/abcdefghijklmno", 403)
	validate(key, "a", "us", "image", "album/0123456789abcde", 403)
	validate(key, "a", "us", "video", "album/abcdefghijklmno", 403)
	request(t, h, "b", "POST", path+"/download", nil, 404)
	linked = true
	request(t, h, "b", "POST", path+"/download", nil, 200)
	request(t, h, "a", "DELETE", path, nil, 409)
	request(t, h, "outsider", "POST", path+"/download", nil, 404)
	linked = false
	request(t, h, "b", "POST", path+"/download", nil, 404)
	if _, e := s.db.Exec("UPDATE objects SET created=unixepoch()-86500 WHERE id=?", id); e != nil {
		t.Fatal(e)
	}
	offline = true
	request(t, h, "b", "POST", path+"/download", nil, 503)
	if e := s.sweepBindings(t.Context()); e == nil {
		t.Fatal("cleaned up while PocketBase was offline")
	}
	obj, _ := s.db.get(t.Context(), id)
	if obj.State != "ready" {
		t.Fatal("data loss during outage")
	}
	offline = false
	if e := s.sweepBindings(t.Context()); e != nil {
		t.Fatal(e)
	}
	obj, _ = s.db.get(t.Context(), id)
	if obj.State != "deleted" || obj.Wrapped != nil {
		t.Fatal("orphan key not removed")
	}
}
