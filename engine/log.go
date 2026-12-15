package engine

import (
	"fmt"
	"math/rand/v2"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"
)

// In-memory traffic log shown in the app (menu -> Traffic log). Nothing is written to disk and it is
// cleared when the process dies. Query strings are never logged, only host and a shortened path.

const maxLogLines = 1500

var (
	logMu    sync.Mutex
	logLines []string
)

// The log reads like xray-core's:
//
//	2026/12/15 12:18:23.404824 from tcp:127.0.0.1:62897 accepted tcp:www.google.com:443 [http-in -> worker]
//	2026/12/15 12:18:23.409358 [Info] [757776999] app/dispatcher: taking detour [worker] for [tcp:www.google.com:443]
//
// Access lines ("from .. accepted .. [in -> out]") carry no level and no session id; everything else is
// "[Level] [session id] component: message", and the session id is left out for events outside any connection.
const tsLayout = "2006/01/02 15:04:05.000000"

func push(msg string) {
	line := time.Now().Format(tsLayout) + " " + msg
	logMu.Lock()
	defer logMu.Unlock()
	logLines = append(logLines, line)
	if len(logLines) > maxLogLines {
		logLines = append([]string(nil), logLines[len(logLines)-maxLogLines*3/4:]...)
	}
}

// newSID returns a session id for one connection (never 0: 0 means "no session").
func newSID() uint32 { return rand.Uint32()%0xFFFFFFFE + 1 }

// xlog writes "[level] [sid] component: message". level is Debug, Info, Warning or Error.
func xlog(level string, sid uint32, comp, format string, a ...any) {
	p := "[" + level + "] "
	if sid != 0 {
		p += "[" + strconv.FormatUint(uint64(sid), 10) + "] "
	}
	push(p + comp + ": " + fmt.Sprintf(format, a...))
}

// accessf writes the access line of a connection: from tcp:SRC accepted tcp:DST [inbound -> outbound].
func accessf(from net.Addr, to, in, out string) {
	src := "unknown"
	if from != nil {
		src = from.Network() + ":" + from.String()
	}
	push("from " + src + " accepted " + to + " [" + in + " -> " + out + "]")
}

// logf: events that belong to no connection (app/engine).
func logf(format string, a ...any) { xlog("Info", 0, "app/engine", format, a...) }

// Logs returns the traffic log, oldest line first.
func Logs() string {
	logMu.Lock()
	defer logMu.Unlock()
	return strings.Join(logLines, "\n")
}

// ClearLogs empties the traffic log.
func ClearLogs() {
	logMu.Lock()
	logLines = nil
	logMu.Unlock()
}

func ms(t time.Time) int64 { return time.Since(t).Milliseconds() }

func human(n int64) string {
	switch {
	case n < 1<<10:
		return fmt.Sprintf("%dB", n)
	case n < 1<<20:
		return fmt.Sprintf("%.1fKB", float64(n)/(1<<10))
	default:
		return fmt.Sprintf("%.1fMB", float64(n)/(1<<20))
	}
}

// shortPath drops the query/fragment and truncates, so logs don't capture search terms or tokens.
func shortPath(p string) string {
	if i := strings.IndexAny(p, "?#"); i >= 0 {
		p = p[:i]
	}
	if len(p) > 60 {
		p = p[:60] + "…"
	}
	return p
}

// clip makes s single-line and at most n bytes.
func clip(s string, n int) string {
	s = strings.Join(strings.Fields(s), " ")
	if len(s) > n {
		s = s[:n] + "…"
	}
	return s
}
