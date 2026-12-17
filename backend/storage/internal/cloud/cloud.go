// Package cloud describes direct transfers. Implementations never receive media bytes.
package cloud

import "context"

const PartSize = 10 << 20

type Object struct {
	Name   string
	Size   int64
	MD5    string
	Parts  []string
	Job    string
	Remote string
}

type Grant struct {
	URL     string            `json:"url"`
	Headers map[string]string `json:"headers,omitempty"`
}

type Provider interface {
	// Namespace is immutable across host changes, e.g. provider + dedicated folder ID.
	Namespace() string
	Check(context.Context) error
	Begin(context.Context, Object) (string, error)
	Part(context.Context, Object, int) (Grant, error)
	// Finish must reconcile an ambiguous previous commit by name, size and digest.
	Finish(context.Context, Object) (string, error)
	Download(context.Context, Object) (Grant, error)
	Delete(context.Context, Object) error
}
