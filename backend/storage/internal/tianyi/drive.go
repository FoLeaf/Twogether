// SPDX-License-Identifier: AGPL-3.0-only
// Personal drive operations based on OpenList v4.2.10 drivers/189pc.
package tianyi

import (
	"context"
	"crypto/md5"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"twogether/storage/internal/cloud"
)

type row struct {
	ID   json.Number
	Name string
	Size int64
	MD5  string
}
type listing struct {
	FileListAO *struct{ FileList, FolderList []row }
}

func (d *Drive) page(ctx context.Context, page, limit int) ([]row, bool, error) {
	var r listing
	q := url.Values{"folderId": {d.folder}, "fileType": {"0"}, "pageNum": {strconv.Itoa(page)}, "pageSize": {strconv.Itoa(limit)}, "recursive": {"0"}, "orderBy": {"filename"}, "descending": {"false"}}
	if err := d.call(ctx, api+"/listFiles.action", q, nil, nil, &r); err != nil {
		return nil, false, err
	}
	if r.FileListAO == nil {
		return nil, false, errCloud
	}
	l := r.FileListAO
	return l.FileList, len(l.FileList)+len(l.FolderList) >= limit, nil
}
func (d *Drive) Check(ctx context.Context) error {
	_, _, err := d.page(ctx, 1, 1)
	return err
}

// Provision is an explicit, local-only setup action. Normal requests cannot choose a directory.
func (d *Drive) Provision(ctx context.Context, name string) (string, error) {
	var r row
	q := url.Values{"folderName": {name}, "parentFolderId": {d.folder}, "relativePath": {""}}
	if err := d.call(ctx, api+"/createFolder.action", q, nil, url.Values{}, &r); err != nil {
		return "", err
	}
	if !validID(r.ID.String()) || r.Name != name {
		return "", errCloud
	}
	return r.ID.String(), nil
}
func validID(id string) bool { n, e := strconv.ParseUint(id, 10, 64); return e == nil && n > 0 }
func (d *Drive) Begin(ctx context.Context, o cloud.Object) (string, error) {
	var r struct{ Data struct{ UploadFileID string } }
	p := url.Values{"parentFolderId": {d.folder}, "fileName": {o.Name}, "fileSize": {strconv.FormatInt(o.Size, 10)}, "sliceSize": {strconv.Itoa(cloud.PartSize)}, "lazyCheck": {"1"}}
	if err := d.call(ctx, upload+"initMultiUpload", nil, p, nil, &r); err != nil {
		return "", err
	}
	if r.Data.UploadFileID == "" {
		return "", errCloud
	}
	return r.Data.UploadFileID, nil
}

func trusted(raw string) (*url.URL, error) {
	u, err := url.Parse(strings.ReplaceAll(raw, "&amp;", "&"))
	if err != nil || u.User != nil || u.Port() != "" || u.Fragment != "" || (u.Scheme != "https" && u.Scheme != "http") {
		return nil, errCloud
	}
	u.Scheme = "https"
	for _, s := range []string{".189.cn", ".mini189.cn", ".ctyunxs.cn", ".ctyun.cn", ".chinatelecom.cn"} {
		if strings.HasSuffix(strings.ToLower(u.Hostname()), s) {
			return u, nil
		}
	}
	return nil, errCloud
}

func (d *Drive) Part(ctx context.Context, o cloud.Object, i int) (cloud.Grant, error) {
	var r struct {
		UploadUrls map[string]struct{ RequestURL, RequestHeader string }
	}
	h, err := hex.DecodeString(o.Parts[i-1])
	if err != nil {
		return cloud.Grant{}, errCloud
	}
	digest := base64.StdEncoding.EncodeToString(h)
	p := url.Values{"uploadFileId": {o.Job}, "partInfo": {fmt.Sprintf("%d-%s", i, digest)}}
	// Tianyi's encrypted parameter block contains literal base64. It is not a URL query.
	if err := d.call(ctx, upload+"getMultiUploadUrls", nil, p, nil, &r); err != nil {
		return cloud.Grant{}, err
	}
	part := r.UploadUrls["partNumber_"+strconv.Itoa(i)]
	u, err := trusted(part.RequestURL)
	if err != nil {
		return cloud.Grant{}, err
	}
	q := u.Query()
	for k, v := range common() {
		q[k] = v
	}
	u.RawQuery = q.Encode()
	headers := map[string]string{}
	for _, kv := range strings.Split(part.RequestHeader, "&") {
		k, v, ok := strings.Cut(kv, "=")
		if !ok || strings.ContainsAny(v, "\r\n") {
			return cloud.Grant{}, errCloud
		}
		switch strings.ToLower(k) {
		case "authorization", "content-md5", "content-type", "date", "x-amz-limit", "x-amz-date":
			headers[http.CanonicalHeaderKey(k)] = v
		default:
			return cloud.Grant{}, errCloud
		}
	}
	if headers["Content-Md5"] != digest || headers["Authorization"] == "" {
		return cloud.Grant{}, errCloud
	}
	return cloud.Grant{URL: u.String(), Headers: headers}, nil
}

func (d *Drive) find(ctx context.Context, o cloud.Object) (string, error) {
	for i := 1; i <= 100; i++ {
		files, more, err := d.page(ctx, i, 500)
		if err != nil {
			return "", err
		}
		for _, f := range files {
			if f.Name == o.Name {
				if f.Size != o.Size || !strings.EqualFold(f.MD5, o.MD5) || !validID(f.ID.String()) {
					return "", errCloud
				}
				return f.ID.String(), nil
			}
		}
		if !more {
			return "", nil
		}
	}
	return "", errCloud
}

func (d *Drive) Finish(ctx context.Context, o cloud.Object) (string, error) {
	sum := o.MD5
	if len(o.Parts) > 1 {
		sum = fmt.Sprintf("%X", md5.Sum([]byte(strings.Join(o.Parts, "\n"))))
	}
	p := url.Values{"uploadFileId": {o.Job}, "fileMd5": {o.MD5}, "sliceMd5": {sum}, "lazyCheck": {"1"}, "isLog": {"0"}, "opertype": {"1"}}
	var r struct {
		File struct {
			UserFileID        json.Number
			FileSize          int64
			FileName, FileMd5 string
		}
	}
	err := d.call(ctx, upload+"commitMultiUploadFile", nil, p, nil, &r)
	f := r.File
	if err == nil && f.FileName == o.Name && f.FileSize == o.Size && strings.EqualFold(f.FileMd5, o.MD5) && validID(f.UserFileID.String()) {
		return f.UserFileID.String(), nil
	}
	// A timeout after successful commit is retriable. Never accept a name alone.
	if id, e := d.find(ctx, o); e == nil && id != "" {
		return id, nil
	}
	return "", errCloud
}
func (d *Drive) Download(ctx context.Context, o cloud.Object) (cloud.Grant, error) {
	var r struct{ FileDownloadURL string }
	if !validID(o.Remote) {
		return cloud.Grant{}, errCloud
	}
	q := url.Values{"fileId": {o.Remote}, "dt": {"3"}, "flag": {"1"}}
	if err := d.call(ctx, api+"/getFileDownloadUrl.action", q, nil, nil, &r); err != nil {
		return cloud.Grant{}, err
	}
	u, err := trusted(r.FileDownloadURL)
	if err != nil {
		return cloud.Grant{}, err
	}
	// Resolve only the redirect. Never proxy the body.
	req, err := http.NewRequestWithContext(ctx, "GET", u.String(), nil)
	if err != nil {
		return cloud.Grant{}, errCloud
	}
	res, err := d.http.Do(req)
	if err != nil {
		return cloud.Grant{}, errCloud
	}
	res.Body.Close()
	switch res.StatusCode {
	case 301, 302, 303, 307, 308:
		u, err = trusted(res.Header.Get("Location"))
		if err != nil {
			return cloud.Grant{}, err
		}
	case 200:
	default:
		return cloud.Grant{}, errCloud
	}
	return cloud.Grant{URL: u.String()}, nil
}
func (d *Drive) Delete(ctx context.Context, o cloud.Object) error {
	id, err := d.find(ctx, o)
	if err != nil || id == "" {
		return err
	}
	if o.Remote != "" && id != o.Remote {
		return errCloud
	}
	info, _ := json.Marshal([]map[string]any{{"fileId": id, "fileName": o.Name, "isFolder": 0}})
	var task struct{ TaskID string }
	if err = d.call(ctx, api+"/batch/createBatchTask.action", nil, nil, url.Values{"type": {"DELETE"}, "taskInfos": {string(info)}}, &task); err != nil || task.TaskID == "" {
		return errCloud
	}
	for range 15 {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(400 * time.Millisecond):
		}
		var result struct{ TaskStatus, FailedCount int }
		if err = d.call(ctx, api+"/batch/checkBatchTask.action", nil, nil, url.Values{"type": {"DELETE"}, "taskId": {task.TaskID}}, &result); err != nil {
			return err
		}
		if result.FailedCount != 0 || result.TaskStatus == 2 {
			return errCloud
		}
		if result.TaskStatus == 4 {
			return nil
		}
	}
	return errCloud
}
