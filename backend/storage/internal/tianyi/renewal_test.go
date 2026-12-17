package tianyi

import (
	"encoding/json"
	"errors"
	"net/http"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestExpiryUnits(t *testing.T) {
	const now = 1800000000
	for raw, want := range map[string]int64{"": 0, "0": 0, "3600": now + 3600, "1800003600": now + 3600, "1800003600000": now + 3600, "-1": 0, "garbage": 0} {
		got := grantReply{AccessToken: "new", ExpiresIn: json.Number(raw)}.apply(Grant{Refresh: "old"}, now)
		if got.ExpiresAt != want || got.Refresh != "old" {
			t.Errorf("lifetime %q", raw)
		}
	}
}
func TestRenewalPersistsBeforeUse(t *testing.T) {
	var refreshed, saved atomic.Int32
	d := New("123", Grant{Access: "old", Refresh: "r", Issued: time.Now().Unix() - 3600, ExpiresAt: time.Now().Unix() + 1}, func(c Grant) error {
		if c.Access != "fresh" || c.Refresh != "new" || c.ExpiresAt <= time.Now().Unix() {
			return errors.New("bad updated grant")
		}
		if saved.Add(1) == 1 {
			return errors.New("disk unavailable")
		}
		return nil
	})
	d.http.Transport = fakeHTTP(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/api/oauth2/refreshToken.do":
			refreshed.Add(1)
			return simulated(`{"accessToken":"fresh","refreshToken":"new","expiresIn":"7200"}`)
		case "/getSessionForPC.action":
			return simulated(`{"sessionKey":"test","sessionSecret":"1234567890123456"}`)
		default:
			return simulated(`{"fileListAO":{}}`)
		}
	})
	if e := d.Check(t.Context()); e != errPersist {
		t.Fatal("accepted an uncommitted renewal")
	}
	var wg sync.WaitGroup
	for range 12 {
		wg.Go(func() {
			if e := d.Check(t.Context()); e != nil {
				t.Error(e)
			}
		})
	}
	wg.Wait()
	if refreshed.Load() != 1 || saved.Load() != 2 {
		t.Error("duplicate refresh or missed persist")
	}
}
