// Package engine: local MITM proxy that routes every request through a Cloudflare Worker over TLS 1.3 + ECH, with a forced (pinned) IP.
// Build: gomobile bind -target=android -androidapi 24 -o engine.aar .
package engine

import (
	"context"
	"errors"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"
)

const (
	modeCompat = 0 // MITM: local CA decrypts HTTPS, requests are rewritten and sent to the Worker in clear
	modeBlind  = 1 // end-to-end TLS: the Worker is a raw TCP relay and never sees plaintext HTTPS
)

type core struct {
	workerHost, forcedIP, dohIP string
	secret                      string
	mode                        int
	ca                          *localCA
	rt                          *http.Transport
	ln                          net.Listener
	mu                          sync.Mutex
	ech                         []byte
	echExp                      time.Time
}

var cur *core

// Start: dir = the app's private directory; port=0 to pick automatically. Returns the actual port.
// mode: 0 = Compat (MITM rewrite), 1 = Blind (end-to-end TLS through a TCP-relay Worker).
// secret: optional shared key sent to the Worker in Blind mode (empty = none).
func Start(dir, workerHost, forcedIP string, port, mode int, secret string) (int, error) {
	Stop()
	if mode != modeCompat && mode != modeBlind {
		return 0, errors.New("unknown mode")
	}
	var ca *localCA // only Compat mode needs a local CA
	if mode == modeCompat {
		var err error
		if ca, err = loadOrCreateCA(dir); err != nil {
			return 0, err
		}
	}
	// DoH shares the Worker's IP, so no additional IP is exposed
	e := &core{workerHost: workerHost, forcedIP: forcedIP, dohIP: forcedIP, ca: ca, mode: mode, secret: secret}
	e.rt = &http.Transport{
		ForceAttemptHTTP2:   true,
		MaxIdleConnsPerHost: 16,
		IdleConnTimeout:     90 * time.Second,
		DialTLSContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return e.dialWorker(ctx, []string{"h2", "http/1.1"})
		},
	}
	ln, err := net.Listen("tcp", "127.0.0.1:"+strconv.Itoa(port))
	if err != nil {
		return 0, err
	}
	e.ln = ln
	cur = e
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go e.serveClient(c)
		}
	}()
	return ln.Addr().(*net.TCPAddr).Port, nil
}

func Stop() {
	if cur != nil {
		cur.ln.Close()
		cur.rt.CloseIdleConnections()
		cur = nil
	}
}

// CACertPEM: for the user to install into Android. Empty in Blind mode (no local CA).
func CACertPEM() string {
	if cur == nil || cur.ca == nil {
		return ""
	}
	return string(cur.ca.certPEM)
}

// Probe: tries an ECH handshake. "" = ECH active; non-empty = error (UI shows ⚠ and blocks).
func Probe() string {
	if cur == nil {
		return errors.New("engine not started").Error()
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	c, err := cur.dialWorker(ctx, []string{"http/1.1"})
	if err != nil {
		return err.Error()
	}
	st := c.ConnectionState()
	c.Close()
	if !st.ECHAccepted {
		return "ECH not accepted"
	}
	return ""
}
