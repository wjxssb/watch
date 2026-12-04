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
	mu    sync.Mutex
	file  *os.File // what the runtime writes when it crashes; nothing else goes in it
	notes *os.File // recovered panics, apart, so they can never push a crash report out of reach
}

// crashKeep is how much of a crash report is kept and handed back: the panic line and the failing goroutine's stack
// are at the start, and far shorter than this.
const crashKeep = 64 << 10

// noteMax bounds the notes file while the app runs: recovered panics are written down, but never without end.
const noteMax = 256 << 10

// rotate moves dir/name.txt to dir/name-previous.txt when it holds anything, returning its first max bytes, and opens
// a fresh dir/name.txt, readable by the group of the external app folder (ext_data_rw), so adb can fetch it from a
// release build.
func rotate(dir, name string, max int) ([]byte, *os.File) {
	path := filepath.Join(dir, name+".txt")
	prev := readHead(path, max)
	if len(bytes.TrimSpace(prev)) > 0 {
		kept := filepath.Join(dir, name+"-previous.txt")
		if os.Rename(path, kept) == nil {
			_ = os.Chmod(kept, 0o660)
		}
	} else {
		prev = nil
	}
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o660)
	if err != nil {
		return prev, nil
	}
	_ = f.Chmod(0o660) // the app's umask takes the group bits off at creation
	return prev, f
}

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
	prev, f := rotate(dir, "crash", crashKeep)
	if f == nil {
		return string(prev)
	}
	if err := debug.SetCrashOutput(f, debug.CrashOptions{}); err != nil {
		f.Close()
		return string(prev)
	}
	// What the last run recovered from goes to the log (GoLog); the file itself stays as recovered-previous.txt.
	if notes, nf := rotate(dir, "recovered", 16<<10); nf != nil {
		crash.notes = nf
		if len(notes) > 0 {
			log.Printf("the last run recovered from panics (recovered-previous.txt):\n%s", notes)
		}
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

// guard, deferred at the top of a goroutine of ours, turns a panic there into a note (in the log and recovered.txt)
// instead of the end of the app. Panics in Tailscale's own goroutines are not ours to catch; crash.txt has those.
func guard(where string) {
	if r := recover(); r != nil {
		note(where, r)
	}
}

// guardThen is guard that also runs cleanup after a panic (closing what the goroutine was serving, so nothing waits
// on it for ever). recover only works in the deferred function itself, hence a second one rather than a wrapper.
func guardThen(where string, cleanup func()) {
	if r := recover(); r != nil {
		note(where, r)
		cleanup()
	}
}

func note(where string, r any) {
	text := fmt.Sprintf("recovered (the app went on) %s in %s: %v\n%s\n", time.Now().Format(time.RFC3339), where, r, debug.Stack())
	log.Print(text)
	crash.mu.Lock()
	defer crash.mu.Unlock()
	if crash.notes == nil {
		return
	}
	if st, err := crash.notes.Stat(); err == nil && st.Size()+int64(len(text)) > noteMax {
		return
	}
	_, _ = crash.notes.WriteString(text)
}
