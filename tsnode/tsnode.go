// Package tsnode embeds a userspace Tailscale node in the watch app.
//
// Wear OS has no usable VpnService, so the official Tailscale app cannot run
// there. tsnet needs no VPN permission: the node lives inside this process and
// only this app's traffic uses it. Kotlin talks to the PC through a loopback
// HTTP proxy that this package serves and forwards over the tailnet.
package tsnode

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/hostinfo"
	"tailscale.com/ipn"
	"tailscale.com/net/netmon"
	"tailscale.com/net/netns"
	"tailscale.com/tsnet"
)

// Host is implemented by the Android side.
type Host interface {
	// Interfaces lists the system network interfaces, one per line:
	//   name index mtu up broadcast loopback pointToPoint multicast|addr/prefix addr/prefix
	// Go cannot enumerate interfaces itself on Android 11+ (netlink is denied).
	Interfaces() string
	// BindSocket binds a socket to the network the app wants to use (Wi-Fi when
	// the watch would otherwise go through the phone). Returns false on failure.
	BindSocket(fd int32) bool
	// OnState delivers the current State as JSON whenever it changes.
	OnState(stateJSON string)
	// Log receives short user-relevant lines.
	Log(line string)
}

// Peer is one machine in the tailnet.
type Peer struct {
	Name    string `json:"name"`
	DNSName string `json:"dnsName"`
	IP      string `json:"ip"`
	OS      string `json:"os"`
	Online  bool   `json:"online"`
}

// State is the node state shown by the watch UI.
type State struct {
	// Phase: stopped | starting | needs_login | needs_approval | running | error
	Phase   string `json:"phase"`
	AuthURL string `json:"authUrl,omitempty"`
	Error   string `json:"error,omitempty"`
	Name    string `json:"name,omitempty"`
	IP      string `json:"ip,omitempty"`
	Tailnet string `json:"tailnet,omitempty"`
	User    string `json:"user,omitempty"`
	Peers   []Peer `json:"peers"`
	// Relay is the DERP region in use when no direct path exists yet.
	Relay string `json:"relay,omitempty"`
}

type node struct {
	mu        sync.Mutex
	srv       *tsnet.Server
	lc        *local.Client
	host      Host
	cancel    context.CancelFunc
	state     State
	lastJSON  string
	target    string
	proxyEnd  func() // ends the proxy and every connection through it
	proxyPort int
	wantLogin bool
}

var n = &node{state: State{Phase: "stopped", Peers: []Peer{}}}

// controlURL is empty (Tailscale's own) in every build that ships. A test build names a test control server here with
// -ldflags "-X opencode.watch/tsnode.controlURL=http://…", so the whole Tailscale path can be tried without an account.
var controlURL string

func (x *node) publish() {
	x.mu.Lock()
	b, _ := json.Marshal(x.state)
	s := string(b)
	changed := s != x.lastJSON
	x.lastJSON = s
	h := x.host
	x.mu.Unlock()
	if changed && h != nil {
		h.OnState(s)
	}
}

func (x *node) set(f func(s *State)) {
	x.mu.Lock()
	f(&x.state)
	x.mu.Unlock()
	x.publish()
}

func parseInterfaces(text string) ([]netmon.Interface, error) {
	var out []netmon.Interface
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		head, addrs, _ := strings.Cut(line, "|")
		f := strings.Fields(head)
		if len(f) < 8 {
			continue
		}
		idx, _ := strconv.Atoi(f[1])
		mtu, _ := strconv.Atoi(f[2])
		ni := &net.Interface{Name: f[0], Index: idx, MTU: mtu}
		flag := func(i int, fl net.Flags) {
			if f[i] == "true" {
				ni.Flags |= fl
			}
		}
		flag(3, net.FlagUp)
		flag(4, net.FlagBroadcast)
		flag(5, net.FlagLoopback)
		flag(6, net.FlagPointToPoint)
		flag(7, net.FlagMulticast)
		if ni.Flags&net.FlagUp != 0 {
			ni.Flags |= net.FlagRunning
		}
		iface := netmon.Interface{Interface: ni, AltAddrs: []net.Addr{}}
		for _, a := range strings.Fields(addrs) {
			pfx, err := netip.ParsePrefix(a)
			if err != nil {
				continue
			}
			ip := pfx.Addr().Unmap()
			bits := 32
			if ip.Is6() {
				bits = 128
			}
			iface.AltAddrs = append(iface.AltAddrs, &net.IPNet{IP: net.IP(ip.AsSlice()), Mask: net.CIDRMask(pfx.Bits(), bits)})
		}
		out = append(out, iface)
	}
	return out, nil
}

// Start brings the node up. dir is a private app directory that keeps the node
// key, so the watch stays logged in across restarts.
func Start(dir string, hostname string, model string, osVersion string, host Host) error {
	n.mu.Lock()
	if n.srv != nil {
		n.host = host
		n.mu.Unlock()
		n.publish()
		return nil
	}
	n.host = host
	n.mu.Unlock()

	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	cache := filepath.Join(dir, "cache")
	_ = os.MkdirAll(cache, 0o700)
	os.Setenv("HOME", dir)
	os.Setenv("XDG_CACHE_HOME", cache)
	os.Setenv("XDG_CONFIG_HOME", dir)
	os.Setenv("TMPDIR", cache)
	// No log upload from the watch: saves battery and keeps activity private.
	os.Setenv("TS_NO_LOGS_NO_SUPPORT", "true")
	// The watch has little memory; keep the Go heap small.
	debug.SetGCPercent(50)
	debug.SetMemoryLimit(160 << 20)

	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		n.mu.Lock()
		h := n.host
		n.mu.Unlock()
		if h == nil {
			return nil, errors.New("no host")
		}
		return parseInterfaces(h.Interfaces())
	})
	netns.SetAndroidBindToNetworkFunc(func(fd int) error {
		n.mu.Lock()
		h := n.host
		n.mu.Unlock()
		if h != nil {
			// A failed bind is not fatal: the socket then uses the default network.
			h.BindSocket(int32(fd))
		}
		return nil
	})
	if model != "" {
		hostinfo.SetDeviceModel(model)
	}
	if osVersion != "" {
		hostinfo.SetOSVersion(osVersion)
	}

	srv := &tsnet.Server{
		Dir:        dir,
		Hostname:   hostname,
		ControlURL: controlURL,
		UserLogf: func(format string, args ...any) {
			n.mu.Lock()
			h := n.host
			n.mu.Unlock()
			if h != nil {
				h.Log(fmt.Sprintf(format, args...))
			}
		},
		Logf: func(string, ...any) {},
		// The same port every time. The app's process ends when it is left and is often there again a moment later, and
		// for 6.5 s the PC goes on answering where it heard the last one: at another port the answer to the first
		// handshake is lost, and the second try is 5 s away. (If the port is taken, Tailscale uses any other.)
		Port: 41641,
	}
	n.set(func(s *State) { *s = State{Phase: "starting", Peers: []Peer{}} })
	if err := srv.Start(); err != nil {
		n.set(func(s *State) { s.Phase = "error"; s.Error = err.Error() })
		return err
	}
	lc, err := srv.LocalClient()
	if err != nil {
		srv.Close()
		n.set(func(s *State) { s.Phase = "error"; s.Error = err.Error() })
		return err
	}
	ctx, cancel := context.WithCancel(context.Background())
	n.mu.Lock()
	n.srv = srv
	n.lc = lc
	n.cancel = cancel
	n.mu.Unlock()
	nodeUp(true) // the game relay may run over it from now on

	if err := n.startProxy(); err != nil {
		Stop()
		return err
	}
	// Each loop gets the client it was started with: Stop clears n.lc while they may still be running, and a call
	// on a nil *local.Client is a nil-pointer panic, which in this library aborts the whole app (the watch's SIGABRTs
	// of 12-01 and 12-03 had that signature).
	go n.watch(ctx, lc)
	go n.poll(ctx, lc)
	return nil
}

func (x *node) watch(ctx context.Context, lc *local.Client) {
	for ctx.Err() == nil {
		// A panic in one round is written down and the watch goes on: the app must not die for a state update.
		func() {
			defer guard("watch")
			x.watchOnce(ctx, lc)
		}()
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Second):
		}
	}
}

func (x *node) watchOnce(ctx context.Context, lc *local.Client) {
	{
		w, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
		if err != nil {
			return
		}
		defer w.Close()
		for {
			msg, err := w.Next()
			if err != nil {
				break
			}
			if msg.ErrMessage != nil {
				e := *msg.ErrMessage
				x.set(func(s *State) { s.Error = e })
			}
			if msg.BrowseToURL != nil {
				u := *msg.BrowseToURL
				x.set(func(s *State) { s.AuthURL = u; s.Phase = "needs_login" })
			}
			// The map may be last time's at first (mapKeeper): what is said of the other machines follows the new one.
			if msg.SelfChange != nil && msg.State == nil {
				x.mu.Lock()
				running := x.state.Phase == "running"
				x.mu.Unlock()
				if running {
					x.refresh(ctx, lc)
				}
			}
			if msg.State != nil {
				switch *msg.State {
				case ipn.NeedsLogin:
					x.set(func(s *State) { s.Phase = "needs_login" })
					x.mu.Lock()
					hasURL := x.state.AuthURL != ""
					x.mu.Unlock()
					if !hasURL {
						go func() { defer guard("login"); _ = lc.StartLoginInteractive(ctx) }()
					}
				case ipn.NeedsMachineAuth:
					x.set(func(s *State) { s.Phase = "needs_approval"; s.AuthURL = "" })
				case ipn.Running:
					x.set(func(s *State) { s.Phase = "running"; s.AuthURL = ""; s.Error = "" })
					x.refresh(ctx, lc)
				case ipn.Starting:
					x.set(func(s *State) {
						if s.Phase != "needs_login" {
							s.Phase = "starting"
						}
					})
				case ipn.Stopped:
					// Not while stopping: the node is going away on purpose (Stop cancels ctx before it closes).
					if ctx.Err() == nil {
						go func() {
							defer guard("want-running")
							_, _ = lc.EditPrefs(ctx, &ipn.MaskedPrefs{Prefs: ipn.Prefs{WantRunning: true}, WantRunningSet: true})
						}()
					}
				}
			}
		}
	}
}

func (x *node) poll(ctx context.Context, lc *local.Client) {
	t := time.NewTicker(15 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			x.mu.Lock()
			running := x.state.Phase == "running"
			x.mu.Unlock()
			if running {
				func() {
					defer guard("poll")
					x.refresh(ctx, lc)
				}()
			}
		}
	}
}

func (x *node) refresh(ctx context.Context, lc *local.Client) {
	if ctx.Err() != nil {
		return // stopped: what it would publish now is a node that is gone
	}
	c, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	st, err := lc.Status(c)
	if err != nil || st == nil {
		return
	}
	if k := keeper.Load(); k != nil && st.Self != nil {
		k.check(st.Self.Relay)
	}
	peers := []Peer{}
	for _, p := range st.Peer {
		ip := ""
		for _, a := range p.TailscaleIPs {
			if a.Is4() {
				ip = a.String()
				break
			}
		}
		if ip == "" {
			continue
		}
		peers = append(peers, Peer{Name: p.HostName, DNSName: strings.TrimSuffix(p.DNSName, "."), IP: ip, OS: p.OS, Online: p.Online})
	}
	sort.Slice(peers, func(i, j int) bool {
		if peers[i].Online != peers[j].Online {
			return peers[i].Online
		}
		return peers[i].Name < peers[j].Name
	})
	x.set(func(s *State) {
		s.Peers = peers
		if st.Self != nil {
			s.Name = st.Self.HostName
			s.Relay = st.Self.Relay
			for _, a := range st.Self.TailscaleIPs {
				if a.Is4() {
					s.IP = a.String()
				}
			}
			if u, ok := st.User[st.Self.UserID]; ok {
				s.User = u.LoginName
			}
		}
		if st.CurrentTailnet != nil {
			s.Tailnet = st.CurrentTailnet.Name
		}
	})
}

func (x *node) startProxy() error {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return err
	}
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			x.mu.Lock()
			srv := x.srv
			x.mu.Unlock()
			if srv == nil {
				return nil, errors.New("tailscale node stopped")
			}
			return srv.Dial(ctx, network, addr)
		},
		MaxIdleConns:          8,
		IdleConnTimeout:       90 * time.Second,
		ResponseHeaderTimeout: 60 * time.Second,
		DisableCompression:    true,
	}
	rp := &httputil.ReverseProxy{
		Rewrite: func(r *httputil.ProxyRequest) {
			x.mu.Lock()
			target := x.target
			x.mu.Unlock()
			r.SetURL(&url.URL{Scheme: "http", Host: target})
			r.Out.Host = target
		},
		Transport:     transport,
		FlushInterval: -1, // event streams must not be buffered
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			w.Header().Set("content-type", "application/json")
			w.WriteHeader(http.StatusBadGateway)
			b, _ := json.Marshal(map[string]string{"error": "tailnet_unreachable", "detail": err.Error()})
			w.Write(b)
		},
	}
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		x.mu.Lock()
		target := x.target
		x.mu.Unlock()
		if target == "" {
			w.Header().Set("content-type", "application/json")
			w.WriteHeader(http.StatusServiceUnavailable)
			io.WriteString(w, `{"error":"no_target"}`)
			return
		}
		rp.ServeHTTP(w, r)
	})
	// Close knows nothing of a connection that has become a WebSocket (a terminal): that one ends with this.
	ctx, over := context.WithCancel(context.Background())
	web := &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 15 * time.Second,
		BaseContext:       func(net.Listener) context.Context { return ctx },
	}
	x.mu.Lock()
	x.proxyEnd = func() { over(); web.Close(); transport.CloseIdleConnections() }
	x.proxyPort = ln.Addr().(*net.TCPAddr).Port
	x.mu.Unlock()
	go web.Serve(ln)
	return nil
}

// ProxyPort is the loopback port that forwards HTTP, event streams and
// WebSockets to the target machine over the tailnet. 0 when stopped.
func ProxyPort() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.proxyPort
}

// SetTarget selects the machine to forward to, as "ip:port".
func SetTarget(hostPort string) {
	n.mu.Lock()
	n.target = hostPort
	n.mu.Unlock()
}

// Probe fetches http://hostPort/watch/hello over the tailnet and returns the
// body, or "" when no gateway answers there.
func Probe(hostPort string, timeoutMs int) string {
	n.mu.Lock()
	srv := n.srv
	n.mu.Unlock()
	if srv == nil {
		return ""
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	tr := &http.Transport{DialContext: srv.Dial, DisableKeepAlives: true}
	defer tr.CloseIdleConnections()
	req, err := http.NewRequestWithContext(ctx, "GET", "http://"+hostPort+"/watch/hello", nil)
	if err != nil {
		return ""
	}
	res, err := (&http.Client{Transport: tr}).Do(req)
	if err != nil {
		return ""
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return ""
	}
	b, _ := io.ReadAll(io.LimitReader(res.Body, 4096))
	return string(b)
}

// StateJSON returns the current State.
func StateJSON() string {
	n.mu.Lock()
	defer n.mu.Unlock()
	b, _ := json.Marshal(n.state)
	return string(b)
}

// Login asks the control server for a fresh login URL; it arrives via OnState.
func Login() {
	n.mu.Lock()
	lc := n.lc
	n.state.AuthURL = ""
	n.mu.Unlock()
	if lc != nil {
		go func() { defer guard("login"); _ = lc.StartLoginInteractive(context.Background()) }()
	}
}

// Logout removes this watch from the tailnet session.
func Logout() {
	n.mu.Lock()
	lc := n.lc
	n.mu.Unlock()
	if lc != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = lc.Logout(ctx)
	}
}

// NetworkChanged tells the node that the system's active network changed.
// defaultInterface is "" when there is no network.
func NetworkChanged(defaultInterface string) {
	netmon.UpdateLastKnownDefaultRouteInterface(defaultInterface)
	n.mu.Lock()
	srv := n.srv
	n.mu.Unlock()
	if srv == nil {
		return
	}
	if mon, ok := srv.Sys().NetMon.GetOK(); ok {
		mon.InjectEvent()
	}
}

// Stop shuts the node down. The login is kept on disk.
func Stop() {
	// The game relay goes with the node, and none starts again until the node is back (nodeUp).
	nodeUp(false)
	n.mu.Lock()
	srv, cancel, end := n.srv, n.cancel, n.proxyEnd
	n.srv, n.lc, n.cancel, n.proxyEnd, n.proxyPort = nil, nil, nil, nil, 0
	n.mu.Unlock()
	// The loops hold their own client; cancelling first means none of them acts on the node while it closes.
	if cancel != nil {
		cancel()
	}
	if end != nil {
		// Every connection is ended first, and both sides are given the time to say so. With the node gone in the middle
		// of it the PC is left without an answer, and calls every 5 s for a watch that is not there; when such a call
		// crosses the watch's own at the next start, neither counts, and the next try is 5 s away.
		end()
		time.Sleep(700 * time.Millisecond)
	}
	if k := keeper.Load(); k != nil {
		k.write()
	}
	if srv != nil {
		srv.Close()
	}
	n.set(func(s *State) { *s = State{Phase: "stopped", Peers: []Peer{}} })
}
