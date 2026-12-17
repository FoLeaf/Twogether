// SPDX-License-Identifier: AGPL-3.0-only
// Personal drive protocol adapted from OpenList v4.2.10 drivers/189pc.
// Standalone implementation, no OpenList process or database at runtime.
package tianyi

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha1"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"

	"strings"
	"sync"
	"time"
)

const (
	api    = "https://api.cloud.189.cn"
	upload = "https://upload.cloud.189.cn/person/"
	appID  = "9317140619"
)

var (
	errCloud   = errors.New("tianyi request failed")
	errSession = errors.New("tianyi session expired")
	errGrant   = errors.New("tianyi grant requires renewal")
)

// Grant is serialized only by the encrypted account store.
type Grant struct {
	ExpiresAt int64 `json:"expires_at,omitempty"`
	Issued    int64 `json:"issued,omitempty"`

	Access  string `json:"access_token"`
	Refresh string `json:"refresh_token"`
	Serial  string `json:"client_sn,omitempty"`
	Push    string `json:"jg_open_id,omitempty"`
}
type session struct {
	Identity string `json:"loginName"`
	Key      string `json:"sessionKey"`
	Secret   string `json:"sessionSecret"`
}
type SaveGrant func(Grant) error
type Drive struct {
	folder   string
	http     *http.Client
	mu       sync.Mutex
	auth     session
	grant    Grant
	save     SaveGrant
	cooldown time.Time
	failure  error
	pending  *Grant
	watch    func(string, string, int64)
}

func New(folder string, g Grant, save SaveGrant) *Drive {
	return &Drive{folder: folder, grant: g, save: save, http: &http.Client{Timeout: 12 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
}
func (d *Drive) Namespace() string { return "tianyi-personal:" + d.folder }

func common() url.Values {
	return url.Values{"clientType": {"TELEPC"}, "version": {"7.2.4.0"}, "channelId": {"web_cloud.189.cn"}, "rand": {fmt.Sprintf("%d_%d", time.Now().UnixNano()%100000, time.Now().UnixNano()%10000000000)}}
}

// The provider mandates this encoding for multipart calls. It is never used for media.
func encode(params url.Values, secret string) string {
	if len(params) == 0 {
		return ""
	}
	b, _ := aes.NewCipher([]byte(secret[:16]))
	raw, _ := url.QueryUnescape(params.Encode())
	data := []byte(raw)
	n := aes.BlockSize - len(data)%aes.BlockSize
	data = append(data, bytes.Repeat([]byte{byte(n)}, n)...)
	for off := 0; off < len(data); off += aes.BlockSize {
		b.Encrypt(data[off:off+aes.BlockSize], data[off:off+aes.BlockSize])
	}
	return fmt.Sprintf("%X", data)
}

func (d *Drive) request(ctx context.Context, s session, endpoint string, q, params, form url.Values, out any) error {
	method := "GET"
	var body io.Reader
	if form != nil {
		method = "POST"
		body = strings.NewReader(form.Encode())
	}
	req, err := http.NewRequestWithContext(ctx, method, endpoint, body)
	if err != nil {
		return errCloud
	}
	if q == nil {
		q = url.Values{}
	}
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	if s.Key != "" {
		date := time.Now().UTC().Format(http.TimeFormat)
		message := fmt.Sprintf("SessionKey=%s&Operate=%s&RequestURI=%s&Date=%s", s.Key, method, req.URL.Path, date)
		if p := encode(params, s.Secret); p != "" {
			q.Set("params", p)
			message += "&params=" + p
		}
		mac := hmac.New(sha1.New, []byte(s.Secret))
		mac.Write([]byte(message))
		req.Header.Set("Signature", fmt.Sprintf("%X", mac.Sum(nil)))
		req.Header.Set("Date", date)
		req.Header.Set("SessionKey", s.Key)
	}
	req.Header.Set("X-Request-ID", rand.Text())
	req.Header.Set("Accept", "application/json;charset=UTF-8")
	req.Header.Set("Referer", "https://cloud.189.cn")
	req.URL.RawQuery = q.Encode()
	res, err := d.http.Do(req)
	if err != nil {
		return errCloud
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, 2<<20))
	if err != nil {
		return errCloud
	}
	if endpoint == renewEndpoint {
		grant, ok := out.(*grantReply)
		if !ok {
			return errCloud
		}
		return decodeRenewal(res.StatusCode, data, grant)
	}
	var st struct {
		Code, ErrorCode, Error string
		Result                 int
		Response               any `json:"res_code"`
	}
	if json.Unmarshal(data, &st) != nil {
		return errCloud
	}
	if st.Response == "UserInvalidOpenToken" || st.ErrorCode == "UserInvalidOpenToken" || st.Code == "UserInvalidOpenToken" {
		return errGrant
	}
	if st.ErrorCode == "InvalidSessionKey" || st.Code == "InvalidSessionKey" || st.Response == "InvalidSessionKey" || bytes.Contains(data, []byte("userSessionBO is null")) {
		return errSession
	}
	if res.StatusCode != 200 || st.Result != 0 || st.Error != "" || st.ErrorCode != "" || (st.Code != "" && st.Code != "SUCCESS") || (st.Response != nil && st.Response != "" && st.Response != "0" && st.Response != float64(0)) {
		return errCloud
	}
	if out != nil && json.Unmarshal(data, out) != nil {
		return errCloud
	}
	return nil
}

// SetObserver is installed once before the account becomes available.
func (d *Drive) SetObserver(fn func(string, string, int64)) { d.watch = fn }
func (d *Drive) session(ctx context.Context, invalid string) (session, error) {
	return d.acquire(ctx, invalid, 0)
}

// VerifyRenewal uses exactly the same persist-before-use path as scheduled renewal.
// The caller must have checked the authorized account and expected generation.
func (d *Drive) VerifyRenewal(ctx context.Context, issued int64) error {
	if issued <= 0 {
		return errors.New("missing issue date")
	}
	_, e := d.acquire(ctx, "", issued)
	return e
}

func (d *Drive) acquire(ctx context.Context, invalid string, expected int64) (session, error) {
	manual := expected > 0
	d.mu.Lock()
	defer d.mu.Unlock()
	now := time.Now()
	if manual && (d.pending != nil || d.grant.Issued <= 0 || d.grant.Issued != expected) {
		return session{}, errors.New("stale request")
	}
	if d.pending != nil {
		if d.save == nil || d.save(*d.pending) != nil {
			return session{}, errPersist
		}
		d.failure = nil
		d.cooldown = time.Time{}
		d.grant = *d.pending
		d.pending = nil
		d.auth = session{}
	}
	valid := d.auth.Key != "" && d.auth.Key != invalid
	// Unknown lifetimes stay unknown. Refresh early only when the provider supplied a TTL.
	due := manual || d.grant.ExpiresAt > 0 && now.Unix() >= d.grant.ExpiresAt-min(int64(300), max(int64(1), (d.grant.ExpiresAt-d.grant.Issued)/10))
	if valid && !due {
		return d.auth, nil
	}
	if now.Before(d.cooldown) && !manual {
		if valid && (d.grant.ExpiresAt == 0 || d.grant.ExpiresAt > now.Unix()) {
			return d.auth, nil
		}
		return session{}, d.failure
	}
	start := time.Now()
	s, err := d.establish(ctx, due, manual)
	if d.watch != nil {
		state := "ok"
		if err != nil {
			state = Failure(err)
		}
		d.watch("session", state, time.Since(start).Milliseconds())
	}
	if err != nil {
		if ctx.Err() == nil && !manual {
			d.failure = err
			d.cooldown = now.Add(20 * time.Second)
			if err == errGrant {
				d.cooldown = now.Add(5 * time.Minute)
			}
		}
		if valid && err != errGrant && err != errPersist && !manual && (d.grant.ExpiresAt == 0 || d.grant.ExpiresAt > time.Now().Unix()) {
			return d.auth, nil
		}
		if !manual {
			d.auth = session{}
		}
		return session{}, err
	}
	d.failure = nil
	d.cooldown = time.Time{}
	d.auth = s
	return s, nil
}

var errPersist = errors.New("tianyi credential persistence failed")

func (d *Drive) establish(ctx context.Context, due, manual bool) (sess session, retErr error) {
	c := d.grant
	if c.Access == "" {
		return session{}, errGrant
	}
	for i := 0; i < 2; i++ {
		if !due || i == 1 || c.Refresh == "" || d.save == nil {
			q := common()
			q.Set("appId", appID)
			q.Set("accessToken", c.Access)
			q.Set("returnType", "JSON")
			if c.Serial != "" {
				q.Set("clientSn", c.Serial)
			}
			if c.Push != "" {
				q.Set("jgOpenId", c.Push)
			}
			var s session
			err := d.request(ctx, session{}, api+"/getSessionForPC.action", q, nil, nil, &s)
			if err == nil && s.Key != "" && len(s.Secret) >= 16 {
				return s, nil
			}
			if err != errGrant || i > 0 || c.Refresh == "" || d.save == nil {
				if err == nil {
					err = errGrant
				}
				return session{}, err
			}
		}
		if d.watch != nil {
			start := time.Now()
			op := "renew"
			if manual {
				op = "renew_check"
			}
			defer func() {
				result := "ok"
				if retErr != nil {
					result = Failure(retErr)
				}
				d.watch(op, result, time.Since(start).Milliseconds())
			}()
		}
		var updated grantReply
		form := url.Values{"clientId": {appID}, "refreshToken": {c.Refresh}, "grantType": {"refresh_token"}, "format": {"json"}}
		// A client disconnect must not interrupt rotation between issue and commit.
		if ctx.Err() != nil {
			return session{}, ctx.Err()
		}
		renewal, stop := context.WithTimeout(context.WithoutCancel(ctx), 15*time.Second)
		err := d.request(renewal, session{}, renewEndpoint, nil, nil, form, &updated)
		stop()
		if err != nil {
			return session{}, err
		}
		if updated.AccessToken == "" {
			return session{}, errGrant
		}
		c = updated.apply(c, time.Now().Unix())
		d.pending = &c
		if d.save(c) != nil {
			return session{}, errPersist
		}
		d.grant = c
		d.pending = nil
	}
	return session{}, errGrant
}

type grantReply struct {
	AccessToken, RefreshToken string
	ExpiresIn                 json.Number
}

func (r grantReply) apply(c Grant, now int64) Grant {
	c.Access = r.AccessToken
	if r.RefreshToken != "" {
		c.Refresh = r.RefreshToken
	}
	c.Issued = now
	c.ExpiresAt = 0
	if ttl, e := r.ExpiresIn.Int64(); e == nil && ttl > 0 {
		const maxAge = 10 * 365 * 86400
		switch {
		case ttl <= maxAge:
			c.ExpiresAt = now + ttl
		case ttl > now && ttl <= now+maxAge:
			c.ExpiresAt = ttl
		case ttl/1000 > now && ttl/1000 <= now+maxAge:
			c.ExpiresAt = ttl / 1000
		}
	}
	return c
}

func (d *Drive) call(ctx context.Context, endpoint string, query, params, form url.Values, out any) error {
	var invalid string
	for i := 0; i < 2; i++ {
		s, err := d.session(ctx, invalid)
		if err != nil {
			return err
		}
		q := common()
		for k, v := range query {
			q[k] = v
		}
		err = d.request(ctx, s, endpoint, q, params, form, out)
		if err != errSession && err != errGrant {
			return err
		}
		invalid = s.Key
	}
	return errSession
}

func Failure(err error) string {
	var detail renewalError
	if errors.As(err, &detail) {
		return string(detail)
	}
	if errors.Is(err, errGrant) {
		return "reauthorize"
	}
	if errors.Is(err, errPersist) {
		return "persist_failed"
	}
	return "unavailable"
}
