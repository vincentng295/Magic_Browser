package engine

import (
	"context"
	"net"
	"net/netip"
	"strings"

	"vnptengine/decoy"
	"vnptengine/decoy/xerr"
)

func init() {
	xerr.Log = func(level, msg string) { xlog(level, 0, "transport/decoy", "%s", msg) }
}

var spoofSNI string

// SetSpoofSNI: the decoy SNI for the next Start, "" = no spoofing.
func SetSpoofSNI(name string) { spoofSNI = name }

// decoyName is the first domain in a list of addresses, "" if there are only IPs.
func decoyName(forced string) string {
	for _, tok := range strings.FieldsFunc(forced, func(r rune) bool { return r == ',' || r == ';' || r == ' ' }) {
		tok = strings.TrimSuffix(strings.Trim(tok, "[]"), ".")
		if _, err := netip.ParseAddr(tok); err != nil && strings.Contains(tok, ".") {
			return strings.ToLower(tok)
		}
	}
	return ""
}

// halfCloser keeps CloseWrite, which the splice paths use, on a wrapped conn.
type halfCloser struct {
	net.Conn
	tcp *net.TCPConn
}

func (h halfCloser) CloseWrite() error { return h.tcp.CloseWrite() }

// withDecoy sends a decoy SNI ahead of the first ClientHello written to c. If it
// can't be set up, c is used as it is.
func (e *core) withDecoy(c net.Conn) net.Conn {
	name := e.spoof
	tcp, ok := c.(*net.TCPConn)
	if name == "" || !ok {
		return c
	}
	opt, ok := decoy.Parse("hello.auto." + name)
	if !ok {
		xlog("Warning", 0, "transport/decoy", "%s can't be used as a decoy SNI", name)
		return c
	}
	d, err := decoy.NewConn(context.Background(), tcp, opt, nil)
	if err != nil {
		xlog("Warning", 0, "transport/decoy", "decoy SNI off for this connection > %v", err)
		return c
	}
	return halfCloser{Conn: d, tcp: tcp}
}
