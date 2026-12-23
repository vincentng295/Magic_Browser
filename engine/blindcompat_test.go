package engine

import (
	"errors"
	"testing"
)

func TestCompatFallback(t *testing.T) {
	refused := &tunnelErr{status: 403, code: "target_not_allowed"}
	if _, ok := compatFallback(refused, "443"); !ok {
		t.Fatal("refused 443 must fall back")
	}
	if _, ok := compatFallback(refused, "22"); ok {
		t.Fatal("non-web port")
	}
	if _, ok := compatFallback(&tunnelErr{code: "forbidden"}, "443"); ok {
		t.Fatal("bad secret")
	}
	if _, ok := compatFallback(errors.New("network down"), "443"); ok {
		t.Fatal("worker unreachable")
	}
}
