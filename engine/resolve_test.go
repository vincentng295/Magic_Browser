package engine

import ("context";"net";"testing")

func TestForcedDomain(t *testing.T) {
	pc, err := net.ListenPacket("udp", "127.0.0.1:53")
	if err != nil { t.Skip(err) }
	defer pc.Close()
	hits := 0
	go func() {
		b := make([]byte, 512)
		for {
			n, a, err := pc.ReadFrom(b)
			if err != nil { return }
			hits++
			q := b[:n]
			r := append([]byte{}, q[:2]...)
			r = append(r, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0)
			i := 12
			for q[i] != 0 { i += int(q[i]) + 1 }
			r = append(r, q[12:i+5]...) // question only
			r = append(r, 0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 172, 67, 168, 158)
			pc.WriteTo(r, a)
		}
	}()
	SetSystemDNS("127.0.0.1")
	e := &core{forcedIP: "api24-normal.tiktokv.com"}
	ip, err := e.forcedAddr(context.Background())
	if err != nil || ip != "172.67.168.158" { t.Fatal(ip, err) }
	ip, _ = e.forcedAddr(context.Background())
	if hits != 1 { t.Fatal("not cached, hits", hits) }
	e2 := &core{forcedIP: "1.2.3.4"}
	if ip, _ := e2.forcedAddr(context.Background()); ip != "1.2.3.4" { t.Fatal(ip) }
	SetSystemDNS("")
	e3 := &core{forcedIP: "x.example.com"}
	if _, err := e3.forcedAddr(context.Background()); err == nil { t.Fatal("expected error with no DNS") }
}
