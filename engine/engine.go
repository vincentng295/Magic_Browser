// Package engine: local MITM proxy, chuyển mọi request qua Cloudflare Worker bằng TLS1.3+ECH, IP ép cố định.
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

type core struct {
	workerHost, forcedIP, dohIP string
	ca                          *localCA
	rt                          *http.Transport
	ln                          net.Listener
	mu                          sync.Mutex
	ech                         []byte
	echExp                      time.Time
}

var cur *core

// Start: dir = thư mục riêng của app; port=0 để tự chọn. Trả về port thực.
func Start(dir, workerHost, forcedIP string, port int) (int, error) {
	Stop()
	ca, err := loadOrCreateCA(dir)
	if err != nil {
		return 0, err
	}
	// DoH dùng chung IP với Worker, không lộ thêm IP nào khác
	e := &core{workerHost: workerHost, forcedIP: forcedIP, dohIP: forcedIP, ca: ca}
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

// CACertPEM: để người dùng cài vào Android.
func CACertPEM() string {
	if cur == nil {
		return ""
	}
	return string(cur.ca.certPEM)
}

// Probe: thử handshake ECH. "" = ECH active; khác rỗng = lỗi (UI hiện ⚠ và chặn).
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
