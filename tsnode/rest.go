package tsnode

import (
	"bufio"
	"os"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"

	"golang.org/x/sys/unix"
)

// Rest is for a process that goes on without a screen: garbage and freed heap go back to the system at once, and so do
// the pages of code and tables that were read in from files (this library alone is about twenty megabytes of them). They
// come back by themselves, one by one, when they are used again.
func Rest() {
	defer guard("rest")
	debug.FreeOSMemory()
	f, err := os.Open("/proc/self/smaps")
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 0, 4096), 64<<10)
	spans := cleanFileSpans(sc)
	for _, s := range spans {
		advise(s, unix.MADV_DONTNEED)
	}
	// This library's own file (the APK it is mapped from): nothing else uses those pages, so they leave memory altogether,
	// and from here on one page is read for one page used, not the thirty-two around it.
	resting.Lock()
	defer resting.Unlock()
	for _, s := range spans {
		if !strings.HasSuffix(s.path, ".apk") && !strings.HasSuffix(s.path, "/libgojni.so") {
			continue
		}
		advise(s, unix.MADV_RANDOM)
		resting.spans[s.start] = s
		if fd, err := unix.Open(s.path, unix.O_RDONLY|unix.O_CLOEXEC, 0); err == nil {
			_ = unix.Fadvise(fd, s.offset, int64(s.end-s.start), unix.FADV_DONTNEED)
			_ = unix.Close(fd)
		}
	}
}

// resting is what Rest has asked to be read one page at a time, each by where it begins (a service rests again and again).
var resting = struct {
	sync.Mutex
	spans map[uintptr]span
}{spans: map[uintptr]span{}}

// Wake is for a screen that is back: what is needed next is read ahead again, as usual.
func Wake() {
	defer guard("wake")
	resting.Lock()
	defer resting.Unlock()
	for _, s := range resting.spans {
		advise(s, unix.MADV_NORMAL)
	}
	clear(resting.spans)
}

func advise(s span, how int) {
	_, _, _ = unix.Syscall(unix.SYS_MADVISE, s.start, s.end-s.start, uintptr(how))
}

type span struct {
	start, end uintptr
	offset     int64
	path       string
}

// cleanFileSpans picks, from /proc/self/smaps, the mappings of files that hold nothing but what the file holds: not
// writable, and no page of them ever changed (relocated tables have changed pages, and those exist nowhere else).
func cleanFileSpans(sc *bufio.Scanner) []span {
	var out []span
	var cur span
	take := false
	done := func() {
		if take {
			out = append(out, cur)
		}
		take = false
	}
	for sc.Scan() {
		key, rest, _ := strings.Cut(sc.Text(), " ")
		if !strings.HasSuffix(key, ":") {
			done()
			a, b, ok := strings.Cut(key, "-")
			f := strings.Fields(rest)
			if !ok || len(f) < 5 || len(f[0]) < 4 {
				continue
			}
			start, err1 := strconv.ParseUint(a, 16, 64)
			end, err2 := strconv.ParseUint(b, 16, 64)
			offset, _ := strconv.ParseInt(f[1], 16, 64)
			path := f[4]
			cur = span{uintptr(start), uintptr(end), offset, path}
			take = err1 == nil && err2 == nil && f[0][1] == '-' && f[0][3] == 'p' &&
				strings.HasPrefix(path, "/") && !strings.HasPrefix(path, "/dev/") && !strings.HasPrefix(path, "/memfd:")
			continue
		}
		switch key {
		case "Rss:":
			take = take && strings.TrimSpace(rest) != "0 kB"
		case "Private_Dirty:", "Shared_Dirty:", "Anonymous:", "Swap:", "Locked:":
			take = take && strings.TrimSpace(rest) == "0 kB"
		}
	}
	done()
	return out
}
