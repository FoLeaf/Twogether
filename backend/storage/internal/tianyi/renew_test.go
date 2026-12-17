package tianyi

import (
	"strings"
	"testing"
)

func TestRefreshResponseVariants(t *testing.T) {
	for _, s := range []string{
		`{"code":0,"result":"0","accessToken":"new","refreshToken":"rotate","expiresIn":3600}`,
		`{"result":0,"access_token":"new","refresh_token":"rotate","expires_in":"3600"}`,
	} {
		var r grantReply
		if err := decodeRenewal(200, []byte(s), &r); err != nil || r.AccessToken != "new" || r.RefreshToken != "rotate" || r.ExpiresIn != "3600" {
			t.Fatal("unexpected response", err)
		}
	}
	for _, s := range []string{
		`{"result":-401,"msg":"private","accessToken":"must-not-store"}`,
		`{"error":"invalid_grant","msg":"private"}`, `{"msg":"private"}`, `no-json-private`,
	} {
		var r grantReply
		err := decodeRenewal(200, []byte(s), &r)
		if err == nil || r.AccessToken != "" || strings.Contains(Failure(err), "private") {
			t.Fatal("unsafe response handling")
		}
	}
}
