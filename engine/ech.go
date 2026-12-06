package engine

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"
)

// Fetches the ECHConfigList from the HTTPS RR (type 65) via DoH at dns.cloudflare.com, connecting to the SAME forced IP as the Worker.
func (e *core) fetchECH(ctx context.Context) ([]byte, time.Duration, error) {
	q := buildDNSQuery(e.workerHost, 65)
	tr := &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 8 * time.Second}).DialContext(ctx, "tcp", e.dohIP+":443")
		},
		TLSClientConfig: &tls.Config{ServerName: "dns.cloudflare.com", MinVersion: tls.VersionTLS12},
	}
	defer tr.CloseIdleConnections()
	u := "https://dns.cloudflare.com/dns-query?dns=" + base64.RawURLEncoding.EncodeToString(q)
	req, _ := http.NewRequestWithContext(ctx, "GET", u, nil)
	req.Header.Set("Accept", "application/dns-message")
	resp, err := (&http.Client{Transport: tr, Timeout: 10 * time.Second}).Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	return parseHTTPSRR(b)
}

func buildDNSQuery(name string, qtype uint16) []byte {
	b := []byte{0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0}
	for _, l := range strings.Split(strings.TrimSuffix(name, "."), ".") {
		b = append(b, byte(len(l)))
		b = append(b, l...)
	}
	b = append(b, 0)
	return binary.BigEndian.AppendUint16(binary.BigEndian.AppendUint16(b, qtype), 1)
}

func skipName(m []byte, p int) (int, error) {
	for p < len(m) {
		l := int(m[p])
		switch {
		case l == 0:
			return p + 1, nil
		case l&0xC0 == 0xC0:
			return p + 2, nil
		default:
			p += 1 + l
		}
	}
	return 0, errors.New("dns: bad name")
}

func parseHTTPSRR(m []byte) ([]byte, time.Duration, error) {
	if len(m) < 12 {
		return nil, 0, errors.New("dns: short")
	}
	qd, an := int(binary.BigEndian.Uint16(m[4:])), int(binary.BigEndian.Uint16(m[6:]))
	p := 12
	var err error
	for i := 0; i < qd; i++ {
		if p, err = skipName(m, p); err != nil {
			return nil, 0, err
		}
		p += 4
	}
	for i := 0; i < an; i++ {
		if p, err = skipName(m, p); err != nil {
			return nil, 0, err
		}
		if p+10 > len(m) {
			return nil, 0, errors.New("dns: truncated")
		}
		typ := binary.BigEndian.Uint16(m[p:])
		ttl := binary.BigEndian.Uint32(m[p+4:])
		rl := int(binary.BigEndian.Uint16(m[p+8:]))
		p += 10
		if p+rl > len(m) {
			return nil, 0, errors.New("dns: truncated")
		}
		rd := m[p : p+rl]
		p += rl
		if typ != 65 || len(rd) < 3 {
			continue
		}
		q := 2 // skip priority
		for q < len(rd) && rd[q] != 0 { // target name (uncompressed)
			q += 1 + int(rd[q])
		}
		q++
		for q+4 <= len(rd) {
			key, l := binary.BigEndian.Uint16(rd[q:]), int(binary.BigEndian.Uint16(rd[q+2:]))
			q += 4
			if q+l > len(rd) {
				break
			}
			if key == 5 {
				return append([]byte(nil), rd[q:q+l]...), time.Duration(ttl) * time.Second, nil
			}
			q += l
		}
	}
	return nil, 0, errors.New("no ECH in HTTPS RR")
}

func (e *core) echConfig(ctx context.Context) ([]byte, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if len(e.ech) > 0 && time.Now().Before(e.echExp) {
		return e.ech, nil
	}
	cfg, ttl, err := e.fetchECH(ctx)
	if err != nil {
		return nil, fmt.Errorf("ECH config: %w", err)
	}
	if ttl < time.Minute {
		ttl = time.Minute
	}
	if ttl > time.Hour {
		ttl = time.Hour
	}
	e.ech, e.echExp = cfg, time.Now().Add(ttl)
	return cfg, nil
}

// dialWorker: TCP straight to forcedIP:443, TLS 1.3 + ECH mandatory. NO fallback to a plain ClientHello.
func (e *core) dialWorker(ctx context.Context, protos []string) (*tls.Conn, error) {
	for attempt := 0; attempt < 2; attempt++ {
		cfg, err := e.echConfig(ctx)
		if err != nil {
			return nil, err
		}
		raw, err := (&net.Dialer{Timeout: 10 * time.Second}).DialContext(ctx, "tcp", e.forcedIP+":443")
		if err != nil {
			return nil, err
		}
		c := tls.Client(raw, &tls.Config{
			ServerName:                     e.workerHost,
			MinVersion:                     tls.VersionTLS13,
			NextProtos:                     protos,
			EncryptedClientHelloConfigList: cfg,
		})
		err = c.HandshakeContext(ctx)
		if err == nil {
			if !c.ConnectionState().ECHAccepted {
				raw.Close()
				return nil, errors.New("ECH not accepted (blocked)")
			}
			return c, nil
		}
		raw.Close()
		var rej *tls.ECHRejectionError
		if errors.As(err, &rej) && attempt == 0 && len(rej.RetryConfigList) > 0 {
			e.mu.Lock()
			e.ech, e.echExp = rej.RetryConfigList, time.Now().Add(10*time.Minute)
			e.mu.Unlock()
			continue
		}
		return nil, fmt.Errorf("ECH handshake failed (blocked): %w", err)
	}
	return nil, errors.New("ECH retry failed")
}
