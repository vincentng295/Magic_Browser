package engine

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strings"
	"sync/atomic"
	"time"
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

// forcedAddr: the IP to connect to for the Worker / Cloudflare. A literal is returned as is; a domain is
// resolved (IPv4) via the system DNS and cached for a minute.
func (e *core) forcedAddr(ctx context.Context) (string, error) {
	if net.ParseIP(e.forcedIP) != nil {
		return e.forcedIP, nil
	}
	e.fmu.Lock()
	defer e.fmu.Unlock()
	if e.fip != "" && time.Now().Before(e.fexp) {
		return e.fip, nil
	}
	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	ips, err := sysResolver().LookupNetIP(cctx, "ip4", strings.TrimSuffix(e.forcedIP, ".")+".")
	if err != nil {
		return "", fmt.Errorf("resolve %s via system DNS: %w", e.forcedIP, err)
	}
	if len(ips) == 0 {
		return "", fmt.Errorf("resolve %s: no A record", e.forcedIP)
	}
	e.fip, e.fexp = ips[0].String(), time.Now().Add(time.Minute)
	if !isCF(net.ParseIP(e.fip)) {
		xlog("Warning", 0, "app/dns", "%s resolves to %s, which is not a Cloudflare address: the Worker will not be reachable there", e.forcedIP, e.fip)
	}
	xlog("Info", 0, "app/dns", "forced host %s -> %s", e.forcedIP, e.fip)
	return e.fip, nil
}

func (e *core) dropForced() {
	e.fmu.Lock()
	e.fip = ""
	e.fmu.Unlock()
}

// dialForced: TCP to the forced IP (or the resolved domain) on the given port.
func (e *core) dialForced(ctx context.Context, port string) (net.Conn, error) {
	ip, err := e.forcedAddr(ctx)
	if err != nil {
		return nil, err
	}
	c, err := (&net.Dialer{Timeout: 10 * time.Second}).DialContext(ctx, "tcp", net.JoinHostPort(ip, port))
	if err != nil {
		e.dropForced() // the address may have changed: resolve again next time
	}
	return c, err
}
