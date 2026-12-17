package tianyi

import (
	"net/http"
	"testing"
	"time"
)

func TestControlledAndScheduledRenewal(t *testing.T) {
	for _, manual := range []bool{false, true} {
		var saved Grant
		var observed []string
		initial := Grant{Access: "old", Refresh: "renew", Issued: time.Now().Unix() - 3600}
		op := "renew_check"
		if !manual {
			initial.ExpiresAt = time.Now().Unix() + 20
			op = "renew"
		}
		d := New("123", initial, func(g Grant) error { saved = g; return nil })
		d.SetObserver(func(kind, outcome string, _ int64) { observed = append(observed, kind+":"+outcome) })
		calls := 0
		d.http.Transport = fakeHTTP(func(r *http.Request) (*http.Response, error) {
			switch r.URL.Path {
			case "/api/oauth2/refreshToken.do":
				calls++
				return simulated(`{"accessToken":"new","refreshToken":"rotated","expiresIn":3600}`)
			case "/getSessionForPC.action":
				if r.URL.Query().Get("accessToken") != "new" || saved.Refresh != "rotated" {
					t.Fatal("credential was not committed first")
				}
				return simulated(`{"sessionKey":"ok","sessionSecret":"0011223344556677"}`)
			default:
				return simulated(`{"fileListAO":{}}`)
			}
		})
		if manual {
			if err := d.VerifyRenewal(t.Context(), initial.Issued); err != nil {
				t.Fatal(err)
			}
			if d.VerifyRenewal(t.Context(), initial.Issued) == nil {
				t.Error("accepted stale drill")
			}
		}
		if err := d.Check(t.Context()); err != nil {
			t.Fatal(err)
		}
		if calls != 1 || len(observed) != 2 || observed[0] != op+":ok" || observed[1] != "session:ok" {
			t.Fatal(calls, observed)
		}
	}
}
