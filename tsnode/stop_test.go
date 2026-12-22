package tsnode

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
)

// What goes through the proxy is ended before the node is, and the PC hears of it: it has nothing left to call for.
func TestThePCHearsThatTheWatchLeaves(t *testing.T) {
	testControl(t)
	if err := Start(t.TempDir(), "watch-test", "", "", quietHost{}); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	pc := &tsnet.Server{Dir: t.TempDir(), Hostname: "pc-test", ControlURL: controlURL, Logf: func(string, ...any) {}}
	defer pc.Close()
	ln, err := pc.Listen("tcp", ":29380")
	if err != nil {
		t.Fatal(err)
	}
	over, typed := make(chan struct{}), make(chan struct{})
	go http.Serve(ln, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Upgrade") != "" { // a terminal: from here on both sides just talk
			c, _, err := w.(http.Hijacker).Hijack()
			if err != nil {
				return
			}
			io.WriteString(c, "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
			io.Copy(io.Discard, c)
			c.Close()
			close(typed)
			return
		}
		io.WriteString(w, "data: hello\n\n")
		w.(http.Flusher).Flush()
		<-r.Context().Done()
		close(over)
	}))
	within(t, "the PC is on the network", func() bool { ip, _ := pc.TailscaleIPs(); return ip.IsValid() })
	ip, _ := pc.TailscaleIPs()
	n.mu.Lock()
	watch := n.lc
	n.mu.Unlock()
	within(t, "the watch finds the PC", func() bool {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		p, err := watch.Ping(ctx, ip, tailcfg.PingDisco)
		return err == nil && p.Err == ""
	})
	SetTarget(fmt.Sprintf("%s:29380", ip))
	defer SetTarget("")
	within(t, "the watch listens to the PC", func() bool {
		res, err := http.Get(fmt.Sprintf("http://127.0.0.1:%d/events", ProxyPort()))
		if err != nil {
			return false
		}
		t.Cleanup(func() { res.Body.Close() })
		return res.StatusCode == 200
	})
	terminal, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", ProxyPort()))
	if err != nil {
		t.Fatal(err)
	}
	defer terminal.Close()
	io.WriteString(terminal, "GET /terminal HTTP/1.1\r\nHost: watch\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
	terminal.SetReadDeadline(time.Now().Add(10 * time.Second))
	if first, err := bufio.NewReader(terminal).ReadString('\n'); err != nil || !strings.Contains(first, " 101 ") {
		t.Fatalf("no terminal: %q %v", first, err)
	}
	Stop()
	for what, heard := range map[string]chan struct{}{"listens": over, "has the terminal open": typed} {
		select {
		case <-heard:
		default:
			t.Errorf("the node is gone, and the PC goes on believing that the watch %s", what)
		}
	}
}
