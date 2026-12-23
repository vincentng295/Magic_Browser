package engine

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"
)

// Cloudflare address detection (used by VPN Mode and the resolver) and DoH.

// https://www.cloudflare.com/ips/
var cfNets = mustCIDRs(
	"173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18",
	"108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17",
	"162.158.0.0/15", "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
	"2400:cb00::/32", "2606:4700::/32", "2803:f800::/32", "2405:b500::/32", "2405:8100::/32",
	"2a06:98c0::/29", "2c0f:f248::/32",
)

func mustCIDRs(l ...string) []*net.IPNet {
	out := make([]*net.IPNet, 0, len(l))
	for _, s := range l {
		_, n, err := net.ParseCIDR(s)
		if err != nil {
			panic(err)
		}
		out = append(out, n)
	}
	return out
}

func isCF(ip net.IP) bool {
	for _, n := range cfNets {
		if n.Contains(ip) {
			return true
		}
	}
	return false
}

// cfInfo is the cached DNS verdict for one host. Treated as immutable once stored.
type cfInfo struct {
	cf  bool
	exp time.Time
}

func cfKey(host string) string { return strings.ToLower(strings.TrimSuffix(host, ".")) }

func (e *core) newDoHClient() *http.Client {
	tr := &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return e.dialForced(ctx, "443")
		},
		TLSClientConfig:     &tls.Config{ServerName: "dns.cloudflare.com", MinVersion: tls.VersionTLS12},
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     60 * time.Second,
	}
	return &http.Client{Transport: tr, Timeout: 10 * time.Second}
}

// dohRaw asks dns.cloudflare.com (reached through the pinned IP) for any record type.
func (e *core) dohRaw(ctx context.Context, name string, qtype uint16) ([]byte, error) {
	u := "https://dns.cloudflare.com/dns-query?dns=" + base64.RawURLEncoding.EncodeToString(buildDNSQuery(name, qtype))
	req, err := http.NewRequestWithContext(ctx, "GET", u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/dns-message")
	resp, err := e.dohc.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("DoH HTTP %d", resp.StatusCode)
	}
	return io.ReadAll(io.LimitReader(resp.Body, 64<<10))
}

// parseAddrs returns the A / AAAA addresses of a DNS answer.
func parseAddrs(m []byte) []net.IP {
	if len(m) < 12 {
		return nil
	}
	qd, an := int(binary.BigEndian.Uint16(m[4:])), int(binary.BigEndian.Uint16(m[6:]))
	p := 12
	var err error
	for i := 0; i < qd; i++ {
		if p, err = skipName(m, p); err != nil {
			return nil
		}
		p += 4
	}
	var ips []net.IP
	for i := 0; i < an; i++ {
		if p, err = skipName(m, p); err != nil || p+10 > len(m) {
			break
		}
		typ := binary.BigEndian.Uint16(m[p:])
		rl := int(binary.BigEndian.Uint16(m[p+8:]))
		p += 10
		if p+rl > len(m) {
			break
		}
		rd := m[p : p+rl]
		p += rl
		if (typ == 1 && rl == 4) || (typ == 28 && rl == 16) {
			ips = append(ips, append(net.IP(nil), rd...))
		}
	}
	return ips
}

// classify tells whether host is served from Cloudflare IPs (VPN Mode). Cached 5 min.
func (e *core) classify(ctx context.Context, host string) (*cfInfo, error) {
	key := cfKey(host)
	if ip := net.ParseIP(key); ip != nil {
		return &cfInfo{cf: isCF(ip)}, nil
	}
	e.cfMu.Lock()
	if c := e.cfCache[key]; c != nil && time.Now().Before(c.exp) {
		e.cfMu.Unlock()
		return c, nil
	}
	e.cfMu.Unlock()

	type res struct {
		m   []byte
		err error
	}
	ask := func(t uint16) <-chan res {
		ch := make(chan res, 1)
		go func() {
			m, err := e.dohRaw(ctx, key, t)
			ch <- res{m, err}
		}()
		return ch
	}
	a, aaaa := ask(1), ask(28)
	ra, r6 := <-a, <-aaaa
	if ra.err != nil && r6.err != nil {
		return nil, ra.err
	}
	info := &cfInfo{exp: time.Now().Add(5 * time.Minute)}
	for _, r := range []res{ra, r6} {
		if r.err != nil {
			continue
		}
		for _, ip := range parseAddrs(r.m) {
			if isCF(ip) {
				info.cf = true
			}
		}
	}
	e.cfMu.Lock()
	if len(e.cfCache) > 2000 {
		e.cfCache = map[string]*cfInfo{}
	}
	e.cfCache[key] = info
	e.cfMu.Unlock()
	return info, nil
}
