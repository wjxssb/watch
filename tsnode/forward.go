package tsnode

// Game streaming relay: Moonlight (native code in the app) talks to 127.0.0.1 on Sunshine's own ports, and this relays
// each port to the PC over the tailnet — at home Tailscale goes straight over the LAN, away from home wherever the
// watch is. TCP for the HTTP/HTTPS/RTSP control, UDP for video, audio and input; each UDP client port gets its own
// tailnet flow, and the replies go back to the port they answer.

import (
	"context"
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
	closers []io.Closer
}

func dialPeer(ctx context.Context, network, addr string) (net.Conn, error) {
	n.mu.Lock()
	srv := n.srv
	n.mu.Unlock()
	if srv != nil {
		return srv.Dial(ctx, network, addr)
	}
	// No Tailscale node (direct mode, the emulator): the plain network.
	var d net.Dialer
	return d.DialContext(ctx, network, addr)
}

// Forward relays the loopback ports to target (an IP) over the tailnet: tcpPorts and udpPorts are comma-separated.
// Called again for the same target it keeps the relay as it is; for another target it moves it. Returns "" or an
// error.
func Forward(target string, tcpPorts string, udpPorts string) string {
	fw.mu.Lock()
	defer fw.mu.Unlock()
	if fw.target == target && len(fw.closers) > 0 {
		return ""
	}
	stopLocked()
	for _, p := range split(tcpPorts) {
		ln, err := net.Listen("tcp", "127.0.0.1:"+p)
		if err != nil {
			stopLocked()
			return "tcp " + p + ": " + err.Error()
		}
		fw.closers = append(fw.closers, ln)
		go acceptTCP(ln, net.JoinHostPort(target, p))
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

func acceptTCP(ln net.Listener, to string) {
	for {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			up, err := dialPeer(ctx, "tcp", to)
			cancel()
			if err != nil {
				c.Close()
				return
			}
			done := make(chan struct{}, 2)
			go func() { io.Copy(up, c); closeWrite(up); done <- struct{}{} }()
			go func() { io.Copy(c, up); closeWrite(c); done <- struct{}{} }()
			<-done
			<-done
			c.Close()
			up.Close()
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
	pc    net.PacketConn
	to    string
	mu    sync.Mutex
	flows map[string]net.Conn
}

func (r *udpRelay) Close() error {
	err := r.pc.Close()
	r.mu.Lock()
	for _, f := range r.flows {
		f.Close()
	}
	r.flows = map[string]net.Conn{}
	r.mu.Unlock()
	return err
}

func (r *udpRelay) run() {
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
			if r.flows == nil {
				r.mu.Unlock()
				c.Close()
				return
			}
			r.flows[key] = c
			r.mu.Unlock()
			up = c
			// Replies to this client port, until the flow is closed (relay stopped) or the PC stops answering.
			go func(up net.Conn, back net.Addr, key string) {
				b := make([]byte, 65536)
				for {
					up.SetReadDeadline(time.Now().Add(2 * time.Minute))
					m, err := up.Read(b)
					if err != nil {
						r.mu.Lock()
						if r.flows[key] == up {
							delete(r.flows, key)
						}
						r.mu.Unlock()
						up.Close()
						return
					}
					r.pc.WriteTo(b[:m], back)
				}
			}(c, from, key)
		}
		up.Write(buf[:nb])
	}
}
