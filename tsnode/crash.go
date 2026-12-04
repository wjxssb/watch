package tsnode

// Crash capture. This library runs inside the app, and a Go panic or fatal error that nothing recovers aborts the
// whole process (SIGABRT). Go writes what went wrong to stderr, which on Android goes nowhere, so the watch kept only
// "Fatal signal 6" and one address. Now the runtime also writes it to a file, and the next start hands it back.

import (
	"bytes"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"runtime/debug"
	"sync"
	"time"
)

var crash struct {
	mu   sync.Mutex
	file *os.File
}

// crashKeep is how much of a crash report is kept and handed back: the panic line and the failing goroutine's stack
// are at the start, and far shorter than this.
const crashKeep = 64 << 10

// noteMax bounds the file while the app runs: recovered panics are written down too, but never without end.
const noteMax = 256 << 10

// CaptureCrashes makes a crash of this library leave its report in dir/crash.txt. It returns the report the previous
// run left there ("" when it ended without one); that report is also kept as dir/crash-previous.txt. Call it once,
// early; later calls return "".
func CaptureCrashes(dir string) string {
	crash.mu.Lock()
	defer crash.mu.Unlock()
	if crash.file != nil {
		return ""
	}
	if err := os.MkdirAll(dir, 0o770); err != nil {
		return ""
	}
	path := filepath.Join(dir, "crash.txt")
	prev := readHead(path, crashKeep)
	if len(bytes.TrimSpace(prev)) > 0 {
		kept := filepath.Join(dir, "crash-previous.txt")
		if os.Rename(path, kept) == nil {
			_ = os.Chmod(kept, 0o660)
		}
	} else {
		prev = nil
	}
	// Readable by the group the external app folder belongs to (ext_data_rw), so adb can fetch it from a release build.
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o660)
	if err != nil {
		return string(prev)
	}
	_ = f.Chmod(0o660) // the app's umask takes the group bits off at creation
	if err := debug.SetCrashOutput(f, debug.CrashOptions{}); err != nil {
		f.Close()
		return string(prev)
	}
	crash.file = f
	return string(prev)
}

func readHead(path string, max int) []byte {
	f, err := os.Open(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	b := make([]byte, max)
	k, _ := f.Read(b)
	return b[:k]
}

// guard, deferred at the top of a goroutine of ours, turns a panic there into a note (in the log and the crash file)
// instead of the end of the app. Panics in Tailscale's own goroutines are not ours to catch; the crash file has those.
func guard(where string) {
	r := recover()
	if r == nil {
		return
	}
	note := fmt.Sprintf("recovered (the app went on) %s in %s: %v\n%s\n", time.Now().Format(time.RFC3339), where, r, debug.Stack())
	log.Print(note)
	crash.mu.Lock()
	defer crash.mu.Unlock()
	if crash.file == nil {
		return
	}
	if st, err := crash.file.Stat(); err == nil && st.Size()+int64(len(note)) > noteMax {
		return
	}
	_, _ = crash.file.WriteString(note)
}
