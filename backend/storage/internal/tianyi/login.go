// SPDX-License-Identifier: AGPL-3.0-only
// User-confirmed QR login, adapted from OpenList v4.2.10 drivers/189pc.
// Only the rendered QR is sent to the SSH administrator. Cookies live in memory.
package tianyi

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"strings"
	"time"

	"github.com/skip2/go-qrcode"
)

const loginBase = "https://open.e.189.cn/api/logbox/oauth2/"
const returnPage = "https://m.cloud.189.cn/zhuanti/2020/loginErrorPc/index.html"

type QR struct {
	client                 *http.Client
	headers                http.Header
	param, uuid, encrypted string
}

func (q *QR) post(ctx context.Context, route string, values url.Values, dst any) error {
	req, e := http.NewRequestWithContext(ctx, "POST", loginBase+route, strings.NewReader(values.Encode()))
	if e != nil {
		return errCloud
	}
	req.Header = q.headers.Clone()
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, e := q.client.Do(req)
	if e != nil {
		return errCloud
	}
	defer res.Body.Close()
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 128<<10)).Decode(dst) != nil {
		return errCloud
	}
	return nil
}

func StartQR(ctx context.Context) (*QR, []byte, error) {
	jar, _ := cookiejar.New(nil)
	client := &http.Client{Jar: jar, Timeout: 12 * time.Second, CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) > 4 || req.URL.Scheme != "https" || !strings.HasSuffix(req.URL.Hostname(), ".189.cn") || req.Method != "GET" {
			return http.ErrUseLastResponse
		}
		return nil
	}}
	params := url.Values{"appId": {appID}, "clientType": {"10020"}, "returnURL": {returnPage}, "timeStamp": {fmt.Sprint(time.Now().UnixMilli())}}
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://cloud.189.cn/api/portal/unifyLoginForPC.action?"+params.Encode(), nil)
	resp, e := client.Do(req)
	if e != nil {
		return nil, nil, errors.New("login portal unavailable")
	}
	resp.Body.Close()
	u := resp.Request.URL
	if u.Hostname() != "open.e.189.cn" || u.Query().Get("lt") == "" || u.Query().Get("reqId") == "" {
		return nil, nil, errors.New("login challenge unavailable")
	}
	id, e := rand.Int(rand.Reader, big.NewInt(9000000000))
	if e != nil {
		return nil, nil, errCloud
	}
	q := &QR{client: client, headers: make(http.Header)}
	q.headers.Set("Referer", u.String())
	q.headers.Set("lt", u.Query().Get("lt"))
	q.headers.Set("REQID", u.Query().Get("reqId"))
	q.headers.Set("user-finger", fmt.Sprint(1000000000+id.Int64()))
	var app struct{ Data struct{ ParamID string } }
	if q.post(ctx, "appConf.do", url.Values{"version": {"2.0"}, "appKey": {appID}}, &app) != nil || app.Data.ParamID == "" {
		return nil, nil, errors.New("login configuration unavailable")
	}
	q.param = app.Data.ParamID
	var code struct{ UUID, EncryUUID string }
	if q.post(ctx, "getUUID.do", url.Values{"appId": {appID}}, &code) != nil || code.UUID == "" || code.EncryUUID == "" {
		return nil, nil, errors.New("login QR unavailable")
	}
	q.uuid = code.UUID
	q.encrypted = code.EncryUUID
	png, e := qrcode.Encode(q.uuid, qrcode.Medium, 280)
	if e != nil {
		return nil, nil, errCloud
	}
	return q, png, nil
}

func (q *QR) Poll(ctx context.Context) (string, Grant, error) {
	now := time.Now().In(time.FixedZone("CST", 8*3600))
	var state struct {
		Status      *int
		RedirectURL string
	}
	values := url.Values{
		"appId": {appID}, "clientType": {"1"}, "returnUrl": {returnPage}, "paramId": {q.param},
		"uuid": {q.uuid}, "encryuuid": {q.encrypted}, "cb_SaveName": {"3"}, "isOauth2": {"false"},
		"state": {""}, "date": {now.Format("2006-01-02150405.000")}, "timeStamp": {fmt.Sprint(now.UnixMilli())}}
	if err := q.post(ctx, "qrcodeLoginState.do", values, &state); err != nil || state.Status == nil {
		return "", Grant{}, errCloud
	}
	switch *state.Status {
	case -106:
		return "waiting", Grant{}, nil
	case -11002:
		return "confirm", Grant{}, nil
	case -11001:
		return "expired", Grant{}, nil
	case 0:
	default:
		return "cancelled", Grant{}, nil
	}
	if state.RedirectURL == "" {
		return "", Grant{}, errGrant
	}
	v := common()
	v.Set("returnType", "JSON")
	v.Set("redirectURL", state.RedirectURL)
	var result grantReply
	tmp := New("", Grant{}, nil)
	tmp.http.Jar = q.client.Jar
	if tmp.request(ctx, session{}, api+"/getSessionForPC.action", v, nil, url.Values{}, &result) != nil || result.AccessToken == "" || result.RefreshToken == "" {
		return "", Grant{}, errGrant
	}
	return "authorized", result.apply(Grant{}, now.Unix()), nil
}

type Profile struct {
	Account           string
	CloudCapacityInfo struct{ FreeSize, TotalSize int64 }
}

func (d *Drive) Profile(ctx context.Context) (Profile, error) {
	var p Profile
	if err := d.call(ctx, api+"/portal/getUserSizeInfo.action", nil, nil, nil, &p); err != nil {
		return Profile{}, err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if p.Account == "" {
		p.Account = d.auth.Identity
	}
	if p.Account == "" {
		return Profile{}, errCloud
	}
	return p, nil
}

func (d *Drive) Bind(folder string, save SaveGrant) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.folder = folder
	d.save = save
}
