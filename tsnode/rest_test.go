package tsnode

import (
	"bufio"
	"os"
	"strings"
	"testing"
)

// Made-up mappings in the form of /proc/self/smaps: only the keys that decide are given.
const smaps = `7000000000-7000100000 r-xp 00300000 fe:05 1234                           /data/app/~~x/io.example-y/base.apk
Size:               1024 kB
Rss:                 512 kB
Shared_Dirty:          0 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
Swap:                  0 kB
Locked:                0 kB
VmFlags: rd ex mr mw me
7000100000-7000180000 r--p 00400000 fe:05 1234                           /data/app/~~x/io.example-y/base.apk
Rss:                 128 kB
Private_Dirty:        64 kB
Anonymous:            64 kB
Swap:                  0 kB
7000180000-7000190000 r--p 00480000 fe:05 1234                           /data/app/~~x/io.example-y/base.apk
Rss:                   8 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
Swap:                 12 kB
7000200000-7000210000 rw-p 00000000 fe:05 77                             /system/lib64/libexample.so
Rss:                  16 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
7000300000-7000310000 r--p 00000000 fe:05 78                             /system/framework/example.jar
Rss:                   0 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
7000400000-7000410000 r--s 00000000 fe:05 79                             /system/fonts/Example.ttf
Rss:                  64 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
7000500000-7000510000 r-xp 00000000 00:01 80                             /memfd:jit-cache (deleted)
Rss:                  64 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
7000600000-7000610000 r--p 00000000 00:00 0                              [vvar]
Rss:                   4 kB
Private_Dirty:         0 kB
7000700000-7000710000 r--p 00001000 fe:05 81                             /system/framework/oat/example.odex
Rss:                  32 kB
Private_Dirty:         0 kB
Anonymous:             0 kB
Swap:                  0 kB
Locked:                0 kB
`

func TestOnlyWhatAFileStillHoldsIsGivenBack(t *testing.T) {
	got := cleanFileSpans(bufio.NewScanner(strings.NewReader(smaps)))
	if len(got) != 2 {
		t.Fatalf("want the clean code of the app and the clean system file, got %+v", got)
	}
	if a := got[0]; a.start != 0x7000000000 || a.end != 0x7000100000 || a.offset != 0x300000 || !strings.HasSuffix(a.path, "/base.apk") {
		t.Fatalf("first: %+v", a)
	}
	if b := got[1]; b.start != 0x7000700000 || b.offset != 0x1000 || !strings.HasSuffix(b.path, "/example.odex") {
		t.Fatalf("second: %+v", b)
	}
}

// Everything this very process has read in from files is dropped while it runs, twice, and it goes on as if nothing were.
func TestRestAndWakeLeaveTheProcessWhole(t *testing.T) {
	words := strings.Fields("what was in memory before is there after")
	Rest()
	Rest()
	Wake()
	if strings.Join(words, " ") != "what was in memory before is there after" {
		t.Fatal("memory changed")
	}
	if b, err := os.ReadFile("/proc/self/status"); err != nil || !strings.Contains(string(b), "VmRSS:") {
		t.Fatalf("the process cannot read its own state: %v", err)
	}
	if len(resting.spans) != 0 {
		t.Fatalf("still resting: %+v", resting.spans)
	}
}
