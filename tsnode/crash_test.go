package tsnode

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The child processes below run this same test binary with OCW_CHILD set, so a real crash can be watched from outside.
func TestMain(m *testing.M) {
	switch os.Getenv("OCW_CHILD") {
	case "crash":
		CaptureCrashes(os.Getenv("OCW_DIR"))
		go func() { panic("deliberate crash for the test") }()
		time.Sleep(5 * time.Second)
		os.Exit(0)
	case "guard":
		CaptureCrashes(os.Getenv("OCW_DIR"))
		done := make(chan struct{})
		go func() {
			defer close(done)
			defer guard("test goroutine")
			var m map[string]int
			m["boom"] = 1 // a nil-map write: a panic the guard must catch
		}()
		<-done
		os.Exit(0)
	case "notes-then-crash":
		CaptureCrashes(os.Getenv("OCW_DIR"))
		for i := 0; i < 300; i++ { // far past what the next start reads back of a report
			func() { defer guard("noisy"); panic("noise") }()
		}
		go func() { panic("the crash that matters") }()
		time.Sleep(5 * time.Second)
		os.Exit(0)
	}
	os.Exit(m.Run())
}

func child(t *testing.T, kind, dir string) error {
	cmd := exec.Command(os.Args[0], "-test.run=^$")
	cmd.Env = append(os.Environ(), "OCW_CHILD="+kind, "OCW_DIR="+dir)
	return cmd.Run()
}

func TestACrashLeavesItsReportAndTheNextStartGetsIt(t *testing.T) {
	dir := t.TempDir()
	if err := child(t, "crash", dir); err == nil {
		t.Fatal("the child was meant to crash")
	}
	b, _ := os.ReadFile(filepath.Join(dir, "crash.txt"))
	if !strings.Contains(string(b), "panic: deliberate crash for the test") || !strings.Contains(string(b), "goroutine") {
		t.Fatalf("crash.txt has no report: %q", b)
	}
	// The next start hands it back once and keeps a copy; crash.txt starts empty again.
	got := CaptureCrashes(dir)
	if !strings.Contains(got, "deliberate crash") {
		t.Fatalf("not handed back: %q", got)
	}
	if kept, _ := os.ReadFile(filepath.Join(dir, "crash-previous.txt")); !strings.Contains(string(kept), "deliberate crash") {
		t.Fatalf("no copy kept: %q", kept)
	}
	if now, _ := os.ReadFile(filepath.Join(dir, "crash.txt")); len(now) != 0 {
		t.Fatalf("crash.txt not fresh: %q", now)
	}
	if CaptureCrashes(dir) != "" {
		t.Fatal("a second call handed something back")
	}
}

func TestAGuardedPanicIsWrittenDownAndTheAppGoesOn(t *testing.T) {
	dir := t.TempDir()
	if err := child(t, "guard", dir); err != nil {
		t.Fatalf("the app died: %v", err)
	}
	b, _ := os.ReadFile(filepath.Join(dir, "recovered.txt"))
	if !strings.Contains(string(b), "recovered (the app went on)") || !strings.Contains(string(b), "test goroutine") {
		t.Fatalf("no note: %q", b)
	}
	if c, _ := os.ReadFile(filepath.Join(dir, "crash.txt")); len(c) != 0 {
		t.Fatalf("a recovered panic is not a crash: %q", c)
	}
}

func TestNotesNeverPushTheCrashReportOutOfReach(t *testing.T) {
	dir := t.TempDir()
	if err := child(t, "notes-then-crash", dir); err == nil {
		t.Fatal("the child was meant to crash")
	}
	got := captureFresh(dir)
	if !strings.HasPrefix(strings.TrimSpace(got), "panic: the crash that matters") {
		t.Fatalf("the report handed back does not start with the crash: %.200q", got)
	}
}

// captureFresh is CaptureCrashes as a new process would call it (this one already captures).
func captureFresh(dir string) string {
	crash.mu.Lock()
	f, nf := crash.file, crash.notes
	crash.file, crash.notes = nil, nil
	crash.mu.Unlock()
	got := CaptureCrashes(dir)
	crash.mu.Lock()
	crash.file, crash.notes = f, nf
	crash.mu.Unlock()
	return got
}

func TestGuardThenCleansUpAfterAPanic(t *testing.T) {
	cleaned := false
	func() {
		defer guardThen("test", func() { cleaned = true })
		panic("boom")
	}()
	if !cleaned {
		t.Fatal("no cleanup after the panic")
	}
	ran := false
	func() { defer guardThen("test", func() { ran = true }) }()
	if ran {
		t.Fatal("cleanup ran without a panic")
	}
}

// Stop clears the node's client while its loops may still run; a stopped loop must never call a nil client
// (a nil *local.Client is a nil-pointer panic, and in this library a panic is the end of the app).
func TestStoppedLoopsLeaveAMissingClientAlone(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	x := &node{state: State{Phase: "running", Peers: []Peer{}}}
	done := make(chan struct{})
	go func() {
		defer close(done)
		x.refresh(ctx, nil)
		x.watch(ctx, nil)
		x.poll(ctx, nil)
	}()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("a stopped loop kept running")
	}
}
