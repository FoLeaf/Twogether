// SPDX-License-Identifier: AGPL-3.0-only
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"twogether/storage/internal/tianyi"
)

func env(k, fallback string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return fallback
}
func loopback(addr string) bool {
	host, _, err := net.SplitHostPort(addr)
	return err == nil && net.ParseIP(host).IsLoopback()
}
func run(ctx context.Context) error {
	dir := env("MEDIA_STATE", "/var/lib/twogether-storage")
	if !filepath.IsAbs(dir) {
		return errors.New("MEDIA_STATE must be absolute")
	}
	folder := os.Getenv("MEDIA_FOLDER")
	credentials := filepath.Join(dir, "auth", "drive.json")
	guard, err := os.Open(dir)
	if err != nil {
		return err
	}
	defer guard.Close()
	if err = syscall.Flock(int(guard.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		return errors.New("storage already running; use the private management socket")
	}
	if len(os.Args) == 2 && os.Args[1] == "provision" {
		if folder != "" {
			return errors.New("folder already configured")
		}
		var g tianyi.Grant
		raw, e := os.ReadFile(credentials)
		if e != nil || json.Unmarshal(raw, &g) != nil {
			return errors.New("invalid initial grant")
		}
		d := tianyi.New(env("MEDIA_PARENT", "-11"), g, nil)
		name := "Twogether-" + time.Now().UTC().Format("20060102-150405")
		id, err := d.Provision(ctx, name)
		if err != nil {
			return err
		}
		fmt.Printf("MEDIA_FOLDER=%s\n# %s\n", id, name)
		return nil
	}
	if id, err := strconv.ParseUint(folder, 10, 64); err != nil || id == 0 {
		return errors.New("invalid MEDIA_FOLDER")
	}
	drive := tianyi.New(folder, tianyi.Grant{}, nil)
	if len(os.Args) > 1 && !(len(os.Args) == 2 && os.Args[1] == "check") {
		return errors.New("usage: twogether-storage [provision|check]")
	}
	addr := env("MEDIA_LISTEN", "127.0.0.1:18092")
	pb := env("MEDIA_PB", "http://127.0.0.1:18091")
	target, err := url.Parse(pb)
	if err != nil || !loopback(addr) || !loopback(target.Host) || target.User != nil || target.Scheme != "http" || pb != "http://"+target.Host {
		return errors.New("expected loopback endpoints")
	}
	quota, err := strconv.ParseInt(env("MEDIA_MAX_BYTES", "10737418240"), 10, 64)
	if err != nil || quota < 1 {
		return errors.New("invalid MEDIA_MAX_BYTES")
	}
	key, err := os.ReadFile(env("MEDIA_WRAP_KEY", filepath.Join(os.Getenv("CREDENTIALS_DIRECTORY"), "wrap.key")))
	if err != nil {
		return errors.New("missing wrapping key")
	}
	db, err := openCatalog(filepath.Join(dir, "index"), drive.Namespace(), key)
	if err != nil {
		return err
	}
	defer db.Close()
	registry, err := loadAccounts(db, key, credentials)
	if err != nil {
		return err
	}
	if len(os.Args) == 2 {
		return registry.check(ctx, "")
	}
	rate, err := strconv.ParseInt(env("MEDIA_REPLICA_KIBPS", "0"), 10, 32)
	if err != nil || rate < 0 || (rate > 0 && rate < 32) {
		return errors.New("invalid MEDIA_REPLICA_KIBPS")
	}
	s := &service{replicaBytes: rate * 1024, db: db, accounts: registry, drive: registry.get(drive.Namespace()), auth: pocketbase(pb), quota: quota, slots: make(chan struct{}, 12)}
	srv := &http.Server{Addr: addr, Handler: s.router(), ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 8 * time.Second, WriteTimeout: 40 * time.Second, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 16384}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	s.pb = pb
	closePublisher, err := s.servePublisher(dir)
	if err != nil {
		ln.Close()
		return err
	}
	defer closePublisher()
	child, cancel := context.WithCancel(ctx)
	defer cancel()
	stopped := make(chan struct{})
	go s.workers(child, stopped)
	done := make(chan error, 1)
	go func() { done <- srv.Serve(ln) }()
	log.Print("storage listening on ", addr)
	select {
	case <-ctx.Done():
		shutdown, end := context.WithTimeout(context.Background(), 36*time.Second)
		defer end()
		err = srv.Shutdown(shutdown)
	case err = <-done:
		cancel()
	}
	<-stopped
	return err
}
func main() {
	syscall.Umask(0077)
	if strings.TrimSpace(os.Getenv("TZ")) == "" {
		time.Local = time.UTC
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := run(ctx); err != nil {
		log.Fatal(err)
	}
}
