package engine

import (
	"fmt"
	"os"
	"path/filepath"
	"runtime/debug"
	"time"
)

// crashFile is the same file the app's uncaught-exception handler writes (App.CRASH_FILE); the app shows it at the next launch.
var crashFile string

func setCrashDir(dir string) { crashFile = filepath.Join(dir, "last_crash.txt") }

// recoverLog: `defer recoverLog("where")` at the top of every goroutine that serves a connection.
// A panic in a Go goroutine would otherwise abort the whole app (SIGABRT) without any Java stack trace.
func recoverLog(where string) {
	if r := recover(); r != nil {
		msg := fmt.Sprintf("Go engine panic in %s at %s\n%v\n\n%s", where, time.Now().Format(time.RFC3339), r, debug.Stack())
		xlog("Error", 0, "app/engine", "%s", msg)
		if crashFile != "" {
			_ = os.WriteFile(crashFile, []byte(msg), 0o600)
		}
	}
}
