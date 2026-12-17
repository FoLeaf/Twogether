package main

import (
	"bytes"
	"context"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"

	"twogether/storage/internal/cloud"
)

var errCopy = errors.New("replica verification failed")

type placement struct{ account, remote, state string }

func (s *service) locations(ctx context.Context, id string) ([]placement, error) {
	rows, e := s.db.QueryContext(ctx, `SELECT namespace,remote,state FROM replicas WHERE object_id=?
 ORDER BY EXISTS(SELECT 1 FROM health h WHERE h.namespace=replicas.namespace AND h.op IN ('directory','roundtrip') AND h.failures>=3),
 namespace=(SELECT v FROM settings WHERE k='active') DESC,verified DESC`, id)
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	var out []placement
	for rows.Next() {
		var r placement
		if e = rows.Scan(&r.account, &r.remote, &r.state); e != nil {
			return nil, e
		}
		out = append(out, r)
	}
	return out, rows.Err()
}
func (s *service) downloadReplica(ctx context.Context, a item) (cloud.Grant, error) {
	rows, err := s.locations(ctx, a.ID)
	if err != nil {
		return cloud.Grant{}, errCopy
	}
	for _, r := range rows {
		if r.state != "ready" || r.remote == "" {
			continue
		}
		d := s.provider(r.account)
		if d == nil {
			continue
		}
		o := a.Object
		o.Remote = r.remote
		request, cancel := context.WithTimeout(ctx, 13*time.Second)
		g, e := d.Download(request, o)
		cancel()
		if e == nil {
			return g, nil
		}
		err = e
	}
	if err == nil {
		err = errCopy
	}
	return cloud.Grant{}, err
}
func (s *service) deleteReplicas(ctx context.Context, a item) error {
	rows, e := s.locations(ctx, a.ID)
	if e != nil {
		return e
	}
	var failures error
	for _, r := range rows {
		d := s.provider(r.account)
		o := a.Object
		o.Remote = r.remote
		if d == nil || d.Delete(ctx, o) != nil {
			failures = errCopy
			continue
		}
		if _, e = s.db.ExecContext(ctx, "DELETE FROM replicas WHERE object_id=? AND namespace=? AND state='deleting'", a.ID, r.account); e != nil {
			return e
		}
	}
	return failures
}

var transfer = &http.Client{Timeout: 40 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func transferPart(ctx context.Context, grant cloud.Grant, method string, data []byte, limit int64) ([]byte, error) {
	return sendPart(ctx, grant, method, data, limit, 0)
}

// Keep background uploads off the interactive request budget. Only the
// serialized secondary copy is paced. Direct phone grants are unchanged.
type pacedCopy struct {
	ctx  context.Context
	src  *bytes.Reader
	next time.Time
	rate int64
}

func copyBudget(size, rate int64) time.Duration {
	if rate == 0 {
		return 0
	}
	return time.Duration(size) * time.Second / time.Duration(rate)
}
func replicaBody(ctx context.Context, data []byte, rate int64) io.Reader {
	src := bytes.NewReader(data)
	if rate == 0 {
		return src
	}
	return &pacedCopy{ctx: ctx, src: src, rate: rate}
}
func (r *pacedCopy) Read(buf []byte) (int, error) {
	if r.src.Len() == 0 {
		return 0, io.EOF
	}
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	if wait := time.Until(r.next); wait > 0 {
		select {
		case <-r.ctx.Done():
			return 0, r.ctx.Err()
		case <-time.After(wait):
		}
	}
	n, err := r.src.Read(buf[:min(len(buf), 8192)])
	r.next = time.Now().Add(copyBudget(int64(n), r.rate))
	return n, err
}
func sendPart(ctx context.Context, grant cloud.Grant, method string, data []byte, limit, rate int64) ([]byte, error) {
	req, e := http.NewRequestWithContext(ctx, method, grant.URL, replicaBody(ctx, data, rate))
	if e != nil || req.URL.Scheme != "https" {
		return nil, errCopy
	}
	for k, v := range grant.Headers {
		req.Header.Set(k, v)
	}
	req.Header.Set("Accept-Encoding", "identity")
	client := transfer
	if rate > 0 {
		req.ContentLength = int64(len(data))
		client = &http.Client{Timeout: transfer.Timeout + copyBudget(req.ContentLength, rate), CheckRedirect: transfer.CheckRedirect}
	}
	r, e := client.Do(req)
	if e != nil {
		return nil, errCopy
	}
	defer r.Body.Close()
	if r.StatusCode != 200 {
		return nil, errCopy
	}
	b, e := io.ReadAll(io.LimitReader(r.Body, limit+1))
	if e != nil || int64(len(b)) > limit {
		return nil, errCopy
	}
	return b, nil
}

// A new grant must pass a round trip using disposable random bytes.
func probeDrive(ctx context.Context, d cloud.Provider) (err error) {
	b := make([]byte, 32768)
	rand.Read(b)
	sum := fmt.Sprintf("%X", md5.Sum(b))
	o := cloud.Object{Name: "check-" + rand.Text() + ".bin", Size: int64(len(b)), MD5: sum, Parts: []string{sum}}
	o.Job, err = d.Begin(ctx, o)
	if err != nil {
		return err
	}
	g, err := d.Part(ctx, o, 1)
	if err != nil {
		return err
	}
	if _, err = transferPart(ctx, g, "PUT", b, 65536); err != nil {
		return err
	}
	defer func() {
		clean, cancel := context.WithTimeout(context.Background(), 18*time.Second)
		defer cancel()
		if e := d.Delete(clean, o); e != nil && err == nil {
			err = e
		}
	}()
	o.Remote, err = d.Finish(ctx, o)
	if err != nil {
		return err
	}
	link, err := d.Download(ctx, o)
	if err != nil {
		return err
	}
	check, e := transferPart(ctx, link, "GET", nil, o.Size)
	if e != nil || !bytes.Equal(check, b) {
		return errCopy
	}
	return nil
}

// Serialized background and administrator-requested replication. Normal mobile transfers never use this path.
// Read one part at a time and do not mark the new placement ready until readback succeeds.
func (s *service) replicate(ctx context.Context, id, destination string) error {
	if !objectID.MatchString(id) || destination == "" {
		return errCopy
	}
	s.copyMu.Lock()
	defer s.copyMu.Unlock()
	if ctx.Err() != nil {
		return ctx.Err()
	}
	ctx, cancel := context.WithCancel(ctx)
	l := s.lock(id)
	l.Lock()
	s.copiesMu.Lock()
	if s.copying == nil {
		s.copying = map[string]context.CancelFunc{}
	}
	s.copying[id] = cancel
	s.copiesMu.Unlock()
	a, e := s.db.get(ctx, id)
	l.Unlock()
	defer func() {
		cancel()
		s.copiesMu.Lock()
		delete(s.copying, id)
		s.copiesMu.Unlock()
	}()
	if e != nil || a.State != "ready" || a.Provider == destination {
		return errCopy
	}
	target := s.provider(destination)
	if target == nil {
		return errCopy
	}
	o := a.Object
	o.Remote = ""
	o.Job = ""
	if _, e = s.db.ExecContext(ctx, "INSERT OR IGNORE INTO replicas(object_id,namespace,state) SELECT id,?,'new' FROM objects WHERE id=? AND state='ready'", destination, id); e != nil {
		return e
	}
	var state string
	if e = s.db.QueryRowContext(ctx, "SELECT state,job,remote FROM replicas WHERE object_id=? AND namespace=?", id, destination).Scan(&state, &o.Job, &o.Remote); e != nil {
		return e
	}
	if state == "ready" {
		return nil
	}
	if state == "deleting" {
		return errCopy
	}
	save := func(st string) error {
		result, err := s.db.ExecContext(ctx, "UPDATE replicas SET state=?,job=?,remote=?,verified=CASE WHEN ?='ready' THEN unixepoch() ELSE 0 END WHERE object_id=? AND namespace=? AND state!='deleting'", st, o.Job, o.Remote, st, id, destination)
		if err == nil {
			if n, _ := result.RowsAffected(); n != 1 {
				return errCopy
			}
		}
		return err
	}
	if o.Job == "" && o.Remote == "" {
		o.Job, e = target.Begin(ctx, o)
		if e != nil {
			return e
		}
		if e = save("pending"); e != nil {
			return e
		}
	}
	if state != "committing" {
		link, err := s.downloadReplica(ctx, a)
		if err != nil {
			return err
		}
		h := sha256.New()
		for i, part := range o.Parts {
			offset := int64(i) * cloud.PartSize
			size := min(int64(cloud.PartSize), o.Size-offset)
			req, err := http.NewRequestWithContext(ctx, "GET", link.URL, nil)
			if err != nil || req.URL.Scheme != "https" {
				return errCopy
			}
			req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", offset, offset+size-1))
			req.Header.Set("Accept-Encoding", "identity")
			res, err := transfer.Do(req)
			if err != nil {
				return errCopy
			}
			data, err := io.ReadAll(io.LimitReader(res.Body, size+1))
			res.Body.Close()
			if err != nil || res.StatusCode != 206 || int64(len(data)) != size || fmt.Sprintf("%X", md5.Sum(data)) != part {
				return errCopy
			}
			h.Write(data)
			grant, err := target.Part(ctx, o, i+1)
			if err != nil {
				return err
			}
			if _, err = sendPart(ctx, grant, "PUT", data, 65536, s.replicaBytes); err != nil {
				return err
			}
		}
		if fmt.Sprintf("%x", h.Sum(nil)) != a.Input.SHA256 {
			return errCopy
		}
		if e = save("committing"); e != nil {
			return e
		}
	}
	if o.Remote == "" {
		o.Remote, e = target.Finish(ctx, o)
		if e != nil {
			return e
		}
		o.Job = ""
		if e = save("committing"); e != nil {
			return e
		}
	}
	link, e := target.Download(ctx, o)
	if e != nil {
		return e
	}
	req, e := http.NewRequestWithContext(ctx, "GET", link.URL, nil)
	if e != nil || req.URL.Scheme != "https" {
		return errCopy
	}
	req.Header.Set("Accept-Encoding", "identity")
	res, e := transfer.Do(req)
	if e != nil {
		return errCopy
	}
	defer res.Body.Close()
	h := sha256.New()
	n, e := io.Copy(h, io.LimitReader(res.Body, o.Size+1))
	if res.StatusCode != 200 || e != nil || n != o.Size || fmt.Sprintf("%x", h.Sum(nil)) != a.Input.SHA256 {
		return errCopy
	}
	return save("ready")
}
