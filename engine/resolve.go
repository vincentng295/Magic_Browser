package engine

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"sync/atomic"
	"time"

	"github.com/quic-go/quic-go"
)

// The "forced IP" setting may also be a domain name (e.g. a CDN host that the carrier whitelists).
// A domain is resolved with the DNS servers of the device's real network, by sending UDP/53 queries ourselves
// (Go's pure resolver, no cgo, no getaddrinfo, so netd/the system resolver is not involved). The app reads those
// servers from ConnectivityManager and hands them over with SetSystemDNS. There is deliberately NO fallback to a
// public resolver: that would leak the lookup outside the carrier's DNS.

var (
	sysDNS atomic.Value // []string of IP literals
	dnsRR  atomic.Uint32
)

var errNoDNS = errors.New("no system DNS server known (the app has not reported one)")

// SetSystemDNS: comma-separated IP literals of the active (non-VPN) network's DNS servers. Safe to call at any time.
func SetSystemDNS(servers string) {
	var l []string
	for _, s := range strings.Split(servers, ",") {
		if ip := net.ParseIP(strings.TrimSpace(s)); ip != nil {
			l = append(l, ip.String())
		}
	}
	sysDNS.Store(l)
}

func systemDNS() []string { l, _ := sysDNS.Load().([]string); return l }

func sysResolver() *net.Resolver {
	return &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
		srv := systemDNS()
		if len(srv) == 0 {
			return nil, errNoDNS
		}
		// Go retries a lookup a few times: rotate so a dead server does not eat every attempt
		s := srv[int(dnsRR.Add(1)-1)%len(srv)]
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, net.JoinHostPort(s, "53"))
	}}
}

// pinnedAddrs: the addresses to connect to for the Worker / Cloudflare. The forced host is one or more entries
// (IPv4 / IPv6 literals or domains, separated by commas or spaces). Domains are resolved once through the system DNS,
// both A and AAAA, and the result is pinned for the life of the engine: it is never looked up again (not on expiry,
// not after a failed dial) until the browser is closed or the connection is restarted. The list is ordered for
// Happy Eyeballs (RFC 8305): IPv6 first, then IPv4, alternating; see [race].
func (e *core) pinnedAddrs(ctx context.Context) ([]string, error) {
	e.fmu.Lock()
	defer e.fmu.Unlock()
	if len(e.fips) > 0 {
		return e.fips, nil
	}
	var v4, v6 []string
	seen := map[string]bool{}
	add := func(ip netip.Addr) {
		ip = ip.Unmap().WithZone("")
		if s := ip.String(); !seen[s] {
			seen[s] = true
			if ip.Is6() {
				v6 = append(v6, s)
			} else {
				v4 = append(v4, s)
			}
		}
	}
	var lastErr error
	for _, tok := range strings.FieldsFunc(e.forcedIP, func(r rune) bool { return r == ',' || r == ';' || r == ' ' }) {
		tok = strings.Trim(tok, "[]")
		if ip, err := netip.ParseAddr(tok); err == nil {
			add(ip)
			continue
		}
		cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
		ips, err := sysResolver().LookupNetIP(cctx, "ip", strings.TrimSuffix(tok, ".")+".")
		cancel()
		if err != nil {
			lastErr = fmt.Errorf("resolve %s via system DNS: %w", tok, err)
			continue
		}
		for _, ip := range ips {
			add(ip)
		}
	}
	if len(v4)+len(v6) == 0 {
		if lastErr == nil {
			lastErr = fmt.Errorf("resolve %s: no A or AAAA record", e.forcedIP)
		}
		return nil, lastErr
	}
	// at most two of each family: more only slows a failing connection down
	v4, v6 = v4[:min(len(v4), 2)], v6[:min(len(v6), 2)]
	var out []string
	for i := 0; i < len(v6) || i < len(v4); i++ {
		if i < len(v6) {
			out = append(out, v6[i])
		}
		if i < len(v4) {
			out = append(out, v4[i])
		}
	}
	for _, a := range out {
		if ip, err := netip.ParseAddr(a); err == nil && !isCF(net.IP(ip.AsSlice())) {
			xlog("Warning", 0, "app/dns", "%s is not a Cloudflare address: the Worker will not be reachable there", a)
		}
	}
	e.fips = out
	xlog("Info", 0, "app/dns", "forced host %s -> %s (pinned until the connection is restarted)", e.forcedIP, strings.Join(out, ", "))
	return out, nil
}

// forcedAddr: the preferred pinned address (IPv6 if there is one).
func (e *core) forcedAddr(ctx context.Context) (string, error) {
	a, err := e.pinnedAddrs(ctx)
	if err != nil {
		return "", err
	}
	return a[0], nil
}

// heDelay is the Connection Attempt Delay of RFC 8305: how long an attempt gets before the next address is tried too.
const heDelay = 250 * time.Millisecond

// race is Happy Eyeballs: it starts dialing addrs[0]; whenever an attempt fails, or heDelay passes without a result,
// it starts the next address too. The first success wins; the others are cancelled, and any that still finish are
// closed with drop. Only an attempt that fails with every address returns an error (the last one).
func race[T any](ctx context.Context, addrs []string, dial func(context.Context, string) (T, error), drop func(T)) (T, error) {
	var zero T
	if len(addrs) == 0 {
		return zero, errors.New("no address to dial")
	}
	rctx, cancel := context.WithCancel(ctx)
	defer cancel()
	type result struct {
		v   T
		err error
	}
	ch := make(chan result, len(addrs))
	start := func(a string) { go func() { v, err := dial(rctx, a); ch <- result{v, err} }() }
	reap := func(n int) { // late successes must not leak a connection
		go func() {
			for ; n > 0; n-- {
				if r := <-ch; r.err == nil {
					drop(r.v)
				}
			}
		}()
	}
	start(addrs[0])
	next, pending := 1, 1
	timer := time.NewTimer(heDelay)
	defer timer.Stop()
	var lastErr error
	for pending > 0 {
		select {
		case r := <-ch:
			pending--
			if r.err == nil {
				reap(pending)
				return r.v, nil
			}
			lastErr = r.err
			if next < len(addrs) {
				start(addrs[next])
				next++
				pending++
				timer.Reset(heDelay)
			}
		case <-timer.C:
			if next < len(addrs) {
				start(addrs[next])
				next++
				pending++
				timer.Reset(heDelay)
			}
		case <-ctx.Done():
			reap(pending)
			return zero, ctx.Err()
		}
	}
	return zero, lastErr
}

// dialPinned: Happy Eyeballs over the pinned addresses on port, each attempt made with dial (host:port).
func (e *core) dialPinned(ctx context.Context, port string, dial func(context.Context, string) (net.Conn, error)) (net.Conn, error) {
	addrs, err := e.pinnedAddrs(ctx)
	if err != nil {
		return nil, err
	}
	l := make([]string, len(addrs)) // addrs is the shared pinned list: never modify it
	for i, a := range addrs {
		l[i] = net.JoinHostPort(a, port)
	}
	c, err := race(ctx, l, dial, func(c net.Conn) { c.Close() })
	if err == nil && port == "443" {
		c = e.withDecoy(c)
	}
	return c, err
}

func tcpDial(ctx context.Context, addr string) (net.Conn, error) {
	return (&net.Dialer{Timeout: 10 * time.Second}).DialContext(ctx, "tcp", addr)
}

// dialForced: TCP to the pinned addresses on the given port (Happy Eyeballs).
func (e *core) dialForced(ctx context.Context, port string) (net.Conn, error) {
	return e.dialPinned(ctx, port, tcpDial)
}

// dialQUIC: QUIC to the pinned addresses on :443 (Happy Eyeballs, one UDP socket per attempt).
func (e *core) dialQUIC(ctx context.Context, tlsCfg *tls.Config, qcfg *quic.Config) (*quic.Conn, error) {
	addrs, err := e.pinnedAddrs(ctx)
	if err != nil {
		return nil, err
	}
	l := make([]string, len(addrs))
	for i, a := range addrs {
		l[i] = net.JoinHostPort(a, "443")
	}
	return race(ctx, l, func(c context.Context, a string) (*quic.Conn, error) {
		return quic.DialAddr(c, a, tlsCfg.Clone(), qcfg.Clone())
	}, func(c *quic.Conn) { c.CloseWithError(0, "") })
}
