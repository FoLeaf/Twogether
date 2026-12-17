package tianyi

import (
	"context"

	"fmt"
	"io"
	"net/http"

	"strings"
	"testing"

	"twogether/storage/internal/cloud"
)

type fakeHTTP func(*http.Request) (*http.Response, error)

func (f fakeHTTP) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func simulated(body string) (*http.Response, error) {
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body)), Header: make(http.Header)}, nil
}
func TestGrantRenewal(t *testing.T) {
	var saved Grant
	d := New("123", Grant{Access: "old", Refresh: "renew"}, func(c Grant) error { saved = c; return nil })
	renews := 0
	d.http.Transport = fakeHTTP(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/getSessionForPC.action":
			if r.URL.Query().Get("accessToken") == "old" {
				return simulated(`{"res_code":"UserInvalidOpenToken"}`)
			}
			return simulated(`{"sessionKey":"session","sessionSecret":"0000000000000000"}`)
		case "/api/oauth2/refreshToken.do":
			renews++
			if r.FormValue("refreshToken") != "renew" {
				t.Fatal("refresh credentials")
			}
			return simulated(`{"accessToken":"next","refreshToken":"rotated"}`)
		case "/listFiles.action":
			if r.Header.Get("SessionKey") != "session" || r.URL.Query().Get("folderId") != "123" {
				t.Fatal("session or namespace mismatch")
			}
			return simulated(`{"fileListAO":{"count":0}}`)
		default:
			t.Fatal("unexpected path")
		}
		return nil, errCloud
	})
	for range 2 {
		if err := d.Check(t.Context()); err != nil {
			t.Fatal(err)
		}
	}
	if saved.Refresh != "rotated" || saved.Access != "next" || renews != 1 || saved.ExpiresAt != 0 {
		t.Fatal("failed rotation")
	}
}
func TestTrusted(t *testing.T) {
	for _, s := range []string{"http://127.0.0.1/", "https://localhost/x", "https://a.189.cn.evil.test", "https://a@x.189.cn", "https://x.189.cn:80", "file:///etc/passwd"} {
		if _, err := trusted(s); err == nil {
			t.Fatal("accepted", s)
		}
	}
	if u, err := trusted("http://node.mini189.cn/path?t=abc"); err != nil || u.Scheme != "https" {
		t.Fatal("HTTPS required")
	}
}
func TestRecoverLostCommit(t *testing.T) {
	d := New("123", Grant{}, nil)
	d.auth = session{Key: "ok", Secret: "1234567890123456"}
	reply := func(md string) fakeHTTP {
		return func(r *http.Request) (*http.Response, error) {
			if r.URL.Path == "/person/commitMultiUploadFile" {
				return nil, errCloud
			}
			return simulated(fmt.Sprintf(`{"fileListAO":{"fileList":[{"id":234,"size":65,"md5":%q,"name":"test.bin"}]}}`, md))
		}
	}
	obj := cloud.Object{Name: "test.bin", Size: 65, MD5: strings.Repeat("A", 32), Job: "upload"}
	d.http.Transport = reply("invalid")
	if _, e := d.Finish(context.Background(), obj); e == nil {
		t.Fatal("accepted corrupt object")
	}
	d.http.Transport = reply(obj.MD5)
	if id, e := d.Finish(context.Background(), obj); e != nil || id != "234" {
		t.Fatal("lost commit not recovered")
	}
}
