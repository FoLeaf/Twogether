package tianyi

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strconv"
	"strings"
)

const renewEndpoint = "https://open.e.189.cn/api/oauth2/refreshToken.do"

// Only report classifications and numeric response codes. No serialized
// cloud responses, signed URLs or access credentials in metrics or logs.
type renewalError string

func (e renewalError) Error() string { return string(e) }

func decodeRenewal(status int, data []byte, out *grantReply) error {
	if status != http.StatusOK {
		return renewalError(fmt.Sprintf("renew_http_%d", status))
	}
	var fields map[string]json.RawMessage
	if json.Unmarshal(data, &fields) != nil || fields == nil {
		return renewalError("renew_not_json")
	}
	text := func(keys ...string) string {
		for _, k := range keys {
			b := fields[k]
			if len(b) == 0 || string(b) == "null" {
				continue
			}
			var s string
			if json.Unmarshal(b, &s) == nil {
				return s
			}
			var n json.Number
			if json.Unmarshal(b, &n) == nil {
				return n.String()
			}
		}
		return ""
	}
	code := text("result", "res_code")
	if code != "" && code != "0" && code != "SUCCESS" {
		if i, err := strconv.ParseInt(code, 10, 32); err == nil {
			return renewalError(fmt.Sprintf("renew_provider_%d", i))
		}
		return renewalError("renew_declined")
	}
	if strings.EqualFold(text("error"), "invalid_grant") {
		return errGrant
	}
	access := text("accessToken", "access_token")
	if access == "" {
		return renewalError("renew_missing_access")
	}
	out.AccessToken = access
	out.RefreshToken = text("refreshToken", "refresh_token")
	out.ExpiresIn = json.Number(text("expiresIn", "expires_in"))
	return nil
}
