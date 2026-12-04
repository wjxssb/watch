package tsnode

// Game streaming relay: Moonlight (native code in the app) talks to 127.0.0.1 on Sunshine's own ports, and this relays
// each port to the PC over the tailnet — at home Tailscale goes straight over the LAN, away from home wherever the
// watch is. TCP for the HTTP/HTTPS/RTSP control, UDP for video, audio and input; each UDP client port gets its own
// tailnet flow, and the replies go back to the port they answer.

import (
	"context"
	"errors"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"
)

var fw struct {
	mu      sync.Mutex
	target  string
	plain   bool // direct mode: the plain network, no Tailscale node
	up      bool // the Tailscale node runs (set by Start/Stop under mu)
	closers []io.Closer
}

// nodeUp records whether the Tailscale node runs; going down ends the relay. Start and Stop call it, and Forward
// checks it under the same lock, so no relay is made while the node stops or after it stopped.
func nodeUp(on bool) {
	fw.mu.Lock()
	defer fw.mu.Unlock()
	fw.up = on
	if !on && !fw.plain {
		stopLocked()
	}
}

func dialPeer(ctx context.Context, network, addr string) (net.Conn, error) {
	fw.mu.Lock()
	plain := fw.plain
	fw.mu.Unlock()
	if plain {
		var d net.Dialer
		return d.DialContext(ctx, network, addr)
	}
	n.mu.Lock()
	srv := n.srv
	n.mu.Unlock()
	if srv == nil {
		// Never the plain network in Tailscale mode: the node is down, so this flow fails (and is tried again).
		return nil, errors.New("tailscale node not running")
	}
	return srv.Dial(ctx, network, addr)
}

// Forward relays the loopback ports to target (an IP) over the tailnet — or over the plain network when plain (direct
// mode, the emulator) — : tcpPorts and udpPorts are comma-separated. Called again for the same target it keeps the
// relay as it is; for another target it moves it. Returns "" or an error.
func Forward(target string, tcpPorts string, udpPorts string, plain bool) string {
	fw.mu.Lock()
	defer fw.mu.Unlock()
	if !plain && !fw.up {
		return "tailscale node not running"
	}
	if fw.target == target && fw.plain == plain && len(fw.closers) > 0 {
		return ""
	}
	stopLocked()
	fw.plain = plain
	for _, p := range split(tcpPorts) {
		ln, err := net.Listen("tcp", "127.0.0.1:"+p)
		if err != nil {
			stopLocked()
			return "tcp " + p + ": " + err.Error()
		}
		t := &tcpRelay{ln: ln, to: net.JoinHostPort(target, p), conns: map[net.Conn]struct{}{}}
		fw.closers = append(fw.closers, t)
		go t.run()
	}
	for _, p := range split(udpPorts) {
		pc, err := net.ListenPacket("udp", "127.0.0.1:"+p)
		if err != nil {
			stopLocked()
			return "udp " + p + ": " + err.Error()
		}
		r := &udpRelay{pc: pc, to: net.JoinHostPort(target, p), flows: map[string]net.Conn{}}
		fw.closers = append(fw.closers, r)
		go r.run()
	}
	fw.target = target
	return ""
}

// StopForward ends the relay (every listener and flow).
func StopForward() {
	fw.mu.Lock()
	defer fw.mu.Unlock()
	stopLocked()
}

func stopLocked() {
	for _, c := range fw.closers {
		c.Close()
	}
	fw.closers = nil
	fw.target = ""
}

func split(s string) []string {
	var out []string
	for _, p := range strings.Split(s, ",") {
		p = strings.TrimSpace(p)
		if v, err := strconv.Atoi(p); err == nil && v > 0 && v < 65536 {
			out = append(out, p)
		}
	}
	return out
}

// tcpRelay: a listener and the connections it accepted, all closed by Close (a stopped relay leaves nothing open).
type tcpRelay struct {
	ln     net.Listener
	to     string
	mu     sync.Mutex
	closed bool
	conns  map[net.Conn]struct{}
}

// track adds c to the set; false (and c closed) once the relay is closed.
func (t *tcpRelay) track(c net.Conn) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.closed {
		c.Close()
		return false
	}
	t.conns[c] = struct{}{}
	return true
}

func (t *tcpRelay) untrack(c net.Conn) {
	t.mu.Lock()
	delete(t.conns, c)
	t.mu.Unlock()
	c.Close()
}

func (t *tcpRelay) Close() error {
	err := t.ln.Close()
	t.mu.Lock()
	t.closed = true
	for c := range t.conns {
		c.Close()
	}
	t.conns = map[net.Conn]struct{}{}
	t.mu.Unlock()
	return err
}

func (t *tcpRelay) run() {
	defer guard("tcp relay")
	for {
		c, err := t.ln.Accept()
		if err != nil {
			return
		}
		if !t.track(c) {
			return
		}
		go func() {
			defer guard("tcp flow")
			defer t.untrack(c)
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			up, err := dialPeer(ctx, "tcp", t.to)
			cancel()
			if err != nil || !t.track(up) {
				return
			}
			defer t.untrack(up)
			done := make(chan struct{}, 2)
			// A copy that panics closes both ends, so the other one ends too and the flow is let go.
			both := func() { up.Close(); c.Close() }
			go func() {
				defer func() { done <- struct{}{} }()
				defer guardThen("tcp copy", both)
				io.Copy(up, c)
				closeWrite(up)
			}()
			go func() {
				defer func() { done <- struct{}{} }()
				defer guardThen("tcp copy", both)
				io.Copy(c, up)
				closeWrite(c)
			}()
			<-done
			<-done
		}()
	}
}

func closeWrite(c net.Conn) {
	if cw, ok := c.(interface{ CloseWrite() error }); ok {
		cw.CloseWrite()
	} else {
		c.Close()
	}
}

type udpRelay struct {
	pc     net.PacketConn
	to     string
	mu     sync.Mutex
	closed bool
	flows  map[string]net.Conn
}

func (r *udpRelay) Close() error {
	r.mu.Lock()
	r.closed = true // a dial finishing after this is closed, never added
	for _, f := range r.flows {
		f.Close()
	}
	r.flows = map[string]net.Conn{}
	r.mu.Unlock()
	return r.pc.Close()
}

func (r *udpRelay) run() {
	defer guard("udp relay")
	buf := make([]byte, 65536)
	for {
		nb, from, err := r.pc.ReadFrom(buf)
		if err != nil {
			return
		}
		key := from.String()
		r.mu.Lock()
		up := r.flows[key]
		r.mu.Unlock()
		if up == nil {
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			c, err := dialPeer(ctx, "udp", r.to)
			cancel()
			if err != nil {
				continue
			}
			r.mu.Lock()
			if r.closed {
				r.mu.Unlock()
				c.Close()
				return
			}
			r.flows[key] = c
			r.mu.Unlock()
			up = c
			// Replies to this client port, until the flow is closed (relay stopped) or the PC stops answering.
			go func(up net.Conn, back net.Addr, key string) {
				// However this ends (the PC stops answering, the relay stops, a panic), the flow goes with it, so the
				// next packet from this client port opens a new one instead of feeding a flow nobody reads.
				defer func() {
					r.mu.Lock()
					if r.flows[key] == up {
						delete(r.flows, key)
					}
					r.mu.Unlock()
					up.Close()
				}()
				defer guard("udp replies")
				b := make([]byte, 65536)
				for {
					up.SetReadDeadline(time.Now().Add(2 * time.Minute))
					m, err := up.Read(b)
					if err != nil {
						return
					}
					r.pc.WriteTo(b[:m], back)
				}
			}(c, from, key)
		}
		up.Write(buf[:nb])
	}
}
