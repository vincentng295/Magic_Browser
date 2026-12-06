package engine

import (
	"fmt"
	"strings"
	"sync"
	"time"
)

// In-memory traffic log shown in the app (menu -> Traffic log). Nothing is written to disk and it is
// cleared when the process dies. Query strings are never logged, only host and a shortened path.

const maxLogLines = 400

var (
	logMu    sync.Mutex
	logLines []string
)

func logf(format string, a ...any) {
	line := time.Now().Format("15:04:05.000") + "  " + fmt.Sprintf(format, a...)
	logMu.Lock()
	defer logMu.Unlock()
	logLines = append(logLines, line)
	if len(logLines) > maxLogLines {
		logLines = append([]string(nil), logLines[len(logLines)-maxLogLines*3/4:]...)
	}
}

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
