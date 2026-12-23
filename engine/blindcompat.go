package engine

import (
	"bufio"
	"crypto/tls"
	"errors"
	"net"
	"net/http"
	"strings"
	"time"
)

// Blind mode fallback: when the Worker cannot open a TCP socket to a web destination (Workers refuse Cloudflare-hosted
// sites, among others), that destination is served the Compat way: the browser's TLS ends here (local CA) and the
// requests go to the Worker, which fetch()es them. The Worker sees those requests in clear.

// compatFallback reports whether the failed tunnel should be served in Compat mode. Only the Worker's verdict on the
// destination counts: if the Worker itself is unreachable or refuses us, Compat would fail too.
func compatFallback(err error, port string) (time.Duration, bool) {
	var te *tunnelErr
	if !cfWebPorts[port] || !errors.As(err, &te) {
		return 0, false
	}
	switch te.code {
	case "target_not_allowed":
		return 10 * time.Minute, true
	case "connect_failed", "connect_timeout": // may be temporary: try the tunnel again soon
		return time.Minute, true
	}
	return 0, false
}

func (e *core) useCompat(target string) bool {
	e.compatMu.Lock()
	defer e.compatMu.Unlock()
	return time.Now().Before(e.compat[target])
}

func (e *core) rememberCompat(target string, ttl time.Duration) {
	e.compatMu.Lock()
	defer e.compatMu.Unlock()
	if len(e.compat) > 2000 {
		e.compat = map[string]time.Time{}
	}
	e.compat[strings.ToLower(target)] = time.Now().Add(ttl)
}

// HostCompat reports whether host is currently served in Compat mode inside Blind mode, so the app can warn that the
// Worker sees the content.
func HostCompat(host string) bool {
	e := cur
	if e == nil {
		return false
	}
	prefix := net.JoinHostPort(cfKey(host), "")
	e.compatMu.Lock()
	defer e.compatMu.Unlock()
	for target, exp := range e.compat {
		if strings.HasPrefix(target, prefix) && time.Now().Before(exp) {
			return true
		}
	}
	return false
}

// serveCompatTunnel takes over a CONNECT whose "200 Connection Established" is not sent yet. The first byte tells
// TLS (https / wss) from plain HTTP (ws).
func (e *core) serveCompatTunnel(c net.Conn, br *bufio.Reader, req *http.Request) {
	c.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n"))
	first, err := br.Peek(1)
	if err != nil {
		return
	}
	pc := &prefixConn{Conn: c, r: br}
	if first[0] != 0x16 { // not a TLS handshake record
		e.serveHTTP(pc, "http", req.Host)
		return
	}
	host := req.URL.Hostname()
	tc := tls.Server(pc, &tls.Config{
		NextProtos: []string{"http/1.1"},
		GetCertificate: func(h *tls.ClientHelloInfo) (*tls.Certificate, error) {
			n := h.ServerName
			if n == "" {
				n = host
			}
			return e.ca.leaf(n)
		},
	})
	if err := tc.Handshake(); err != nil {
		return
	}
	e.serveHTTP(tc, "https", req.Host)
}
