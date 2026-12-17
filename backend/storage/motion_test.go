package main

import (
	"strings"
	"testing"
)

func TestMotionCleartextBoundary(t *testing.T) {
	m := manifest{
		MediaType: "image/jpeg",
		MD5:       strings.Repeat("a", 32),
		SHA256:    strings.Repeat("b", 64),
	}
	for range 13 {
		m.Parts = append(m.Parts, m.MD5)
	}
	for _, delta := range []int64{-1, 0, 1} {
		m.Bytes = (128 << 20) + 13*28 + delta
		if m.valid() != (delta <= 0) {
			t.Fatalf("invalid motion size limit for %d bytes", m.Bytes)
		}
	}
}
