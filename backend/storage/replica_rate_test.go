package main

import (
	"bytes"
	"context"
	"io"
	"testing"
	"time"
)

func TestBackgroundCopyLimit(t *testing.T) {
	payload := bytes.Repeat([]byte("x"), 32768)
	start := time.Now()
	data, err := io.ReadAll(replicaBody(t.Context(), payload, 128*1024))
	if err != nil || !bytes.Equal(data, payload) || time.Since(start) < 180*time.Millisecond {
		t.Fatal("copy not paced or payload changed", err)
	}
	ctx, cancel := context.WithCancel(t.Context())
	r := replicaBody(ctx, payload, 65536)
	buf := make([]byte, 8192)
	if _, err := r.Read(buf); err != nil {
		t.Fatal(err)
	}
	cancel()
	if _, err := r.Read(buf); err != context.Canceled {
		t.Fatal("cancel did not stop transfer", err)
	}
	got, err := io.ReadAll(replicaBody(t.Context(), payload, 0))
	if err != nil || !bytes.Equal(got, payload) {
		t.Fatal("unlimited mode changed content")
	}
}
