package engine

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync"
	"time"

	"github.com/quic-go/quic-go"
	"github.com/quic-go/quic-go/http3"
)

// HTTP/3 (QUIC) for Cloudflare-hosted sites in Blind mode (serveCFDirect). Same rules as the TCP path: the pinned
// Cloudflare IP (UDP/443 this time), TLS 1.3 + the site's own ECH config, ECH must be accepted. Switched by SetHTTP3
// like the Worker's HTTP/3. The browser still talks HTTP/1.1 to the local proxy; only the upstream leg is QUIC.
// Any dial failure falls back to the HTTP/2 transport (e.dt) and leaves HTTP/3 alone for that host for a while.
// A UDP timeout also pauses HTTP/3 for every host, so a blocked UDP path costs one timeout, not one per site.

type cfH3Conn struct {
	conn *quic.Conn
	cc   *http3.ClientConn
}

type cfH3State struct {
	mu      sync.Mutex
	tr      http3.Transport
	conns   map[string]*cfH3Conn
	down    map[string]time.Time // per host: no HTTP/3 before this
	allDown time.Time            // UDP looks blocked: no HTTP/3 to any Cloudflare site before this
}

// cfH3Client returns the HTTP/3 connection to host, dialing it if needed. An error means "use HTTP/2".
func (e *core) cfH3Client(host string) (*cfH3Conn, error) {
	key := cfKey(host)
	s := &e.cfh3
	s.mu.Lock()
	defer s.mu.Unlock()
	if c := s.conns[key]; c != nil {
		if c.conn.Context().Err() == nil {
			return c, nil
		}
		delete(s.conns, key)
	}
	now := time.Now()
	if now.Before(s.allDown) || now.Before(s.down[key]) {
		return nil, errors.New("HTTP/3 unavailable")
	}
	ctx, cancel := context.WithTimeout(context.Background(), h3DialTimeout)
	defer cancel()
	conn, err := e.dialCFH3(ctx, key)
	if err != nil {
		if s.down == nil {
			s.down = map[string]time.Time{}
		}
		s.down[key] = now.Add(h3RetryAfter)
		if errors.Is(err, context.DeadlineExceeded) {
			s.allDown = now.Add(h3RetryAfter) // handshake never answered: UDP is probably blocked
		}
		xlog("Info", 0, "transport/internet/h3", "QUIC dial to udp:%s:443 failed > %v, using HTTP/2 for %v", host, err, h3RetryAfter)
		return nil, err
	}
	if s.conns == nil {
		s.conns = map[string]*cfH3Conn{}
	}
	c := &cfH3Conn{conn: conn, cc: s.tr.NewClientConn(conn)}
	s.conns[key] = c
	xlog("Info", 0, "transport/internet/h3", "QUIC connection to udp:%s:443 established (ECH accepted)", host)
	return c, nil
}

func (e *core) dialCFH3(ctx context.Context, host string) (*quic.Conn, error) {
	ip, err := e.forcedAddr(ctx)
	if err != nil {
		return nil, err
	}
	for attempt := 0; attempt < 2; attempt++ {
		info, err := e.classify(ctx, host)
		if err != nil {
			return nil, err
		}
		if len(info.ech) == 0 {
			return nil, fmt.Errorf("%s publishes no ECH config (refused: its name would leak)", host)
		}
		conn, err := quic.DialAddr(ctx, net.JoinHostPort(ip, "443"), &tls.Config{
			ServerName:                     host,
			MinVersion:                     tls.VersionTLS13,
			NextProtos:                     []string{http3.NextProtoH3},
			EncryptedClientHelloConfigList: info.ech,
		}, &quic.Config{MaxIdleTimeout: 30 * time.Second, KeepAlivePeriod: 15 * time.Second})
		if err == nil {
			if !conn.ConnectionState().TLS.ECHAccepted {
				conn.CloseWithError(0, "")
				return nil, errors.New("ECH not accepted by " + host)
			}
			return conn, nil
		}
		var rej *tls.ECHRejectionError
		if errors.As(err, &rej) && attempt == 0 && len(rej.RetryConfigList) > 0 {
			e.cfMu.Lock()
			e.cfCache[cfKey(host)] = &cfInfo{cf: true, ech: rej.RetryConfigList, exp: time.Now().Add(10 * time.Minute)}
			e.cfMu.Unlock()
			continue
		}
		return nil, err
	}
	return nil, errors.New("ECH retry failed")
}

// cfH3Fail drops the connection after a failed request (a reset of one stream by the server is not a failure).
func (e *core) cfH3Fail(host string, c *cfH3Conn, err error) {
	var se *http3.Error
	if errors.As(err, &se) && se.Remote {
		return
	}
	key := cfKey(host)
	s := &e.cfh3
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.conns[key] == c {
		delete(s.conns, key)
		c.conn.CloseWithError(0, "")
		if s.down == nil {
			s.down = map[string]time.Time{}
		}
		s.down[key] = time.Now().Add(h3RetryAfter)
		xlog("Info", 0, "transport/internet/h3", "QUIC request to %s failed > %v, using HTTP/2 for %v", host, err, h3RetryAfter)
	}
}

func (e *core) cfH3Close() {
	s := &e.cfh3
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, c := range s.conns {
		c.conn.CloseWithError(0, "")
		delete(s.conns, k)
	}
}

// directRoundTrip sends r to a Cloudflare site: HTTP/3 if enabled and reachable, else HTTP/2 (or 1.1).
// A request that already went out over HTTP/3 and failed is only repeated if it is replayable.
func (e *core) directRoundTrip(r *http.Request, host string) (*http.Response, error) {
	if !useH3.Load() {
		return e.dt.RoundTrip(r)
	}
	h, _, err := net.SplitHostPort(r.URL.Host)
	if err != nil {
		h = r.URL.Host
	}
	c, err := e.cfH3Client(h)
	if err != nil {
		return e.dt.RoundTrip(r) // nothing was sent: the body is untouched
	}
	q := r.Clone(r.Context())
	if q.Body != nil && q.Body != http.NoBody {
		q.Body = io.NopCloser(q.Body) // http3 closes the body it is given
	}
	resp, err := c.cc.RoundTrip(q)
	if err == nil {
		return resp, nil
	}
	if r.Context().Err() != nil {
		return nil, err // the browser gave up: says nothing about HTTP/3
	}
	e.cfH3Fail(h, c, err)
	if replayable(r) {
		return e.dt.RoundTrip(r)
	}
	return nil, fmt.Errorf("HTTP/3: %w", err)
}
