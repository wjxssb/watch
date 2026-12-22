package tsnode

import (
	"context"
	"sync"
	"sync/atomic"
	"time"

	"tailscale.com/ipn/ipnext"
	"tailscale.com/ipn/ipnlocal"
	"tailscale.com/ipn/ipnlocal/netmapcache"
	"tailscale.com/tailcfg"
	"tailscale.com/tailcfg/nodecap"
	"tailscale.com/types/logger"
)

// mapKeeper writes down who is on the tailnet, for the next start. Tailscale can begin with the map it had last and
// reach the PC at once, before its control server has said who is there. On the watch that is half the time from
// opening the app to its first data (2.6 s without, 1.3 s with it, 2026-12-22), and the app starts anew whenever it is
// looked at. Tailscale keeps such a map only where the tailnet's policy asks for it (the attribute cache-network-maps)
// and clears it everywhere else; so it is written here, and again after each time it was cleared.
//
// An old map lets nobody in: the machine at the other end goes by its own, and the new map replaces this one within a
// second or two.
type mapKeeper struct {
	b    *ipnlocal.LocalBackend
	soon *time.Timer // writes, a moment after this machine's own part of the map has changed
	look *time.Timer // looks, a moment after the rest has changed, whether what was written is still there

	mu   sync.Mutex // never taken in a hook: those run with the backend locked, and writing asks the backend
	dir  string
	home tailcfg.DERPRegionID // the relay this node was at when the map was written
}

const (
	keeperName = "ocwatch-map"
	keptMapDir = "netmap-cache" // where Tailscale looks for it, inside the profile's own directory
)

// keeper is that of the node that is up.
var keeper atomic.Pointer[mapKeeper]

func init() {
	ipnext.RegisterExtension(keeperName, func(_ logger.Logf, sb ipnext.SafeBackend) (ipnext.Extension, error) {
		b, ok := sb.(*ipnlocal.LocalBackend)
		if !ok {
			return nil, ipnext.SkipExtension
		}
		k := &mapKeeper{b: b}
		k.soon = time.AfterFunc(time.Hour, k.write)
		k.look = time.AfterFunc(time.Hour, func() { k.check("") })
		k.soon.Stop()
		k.look.Stop()
		return k, nil
	})
}

func (k *mapKeeper) Name() string { return keeperName }

func (k *mapKeeper) Init(h ipnext.Host) error {
	h.Hooks().OnSelfChange.Add(func(tailcfg.NodeView) { k.soon.Reset(time.Second) })
	h.Hooks().OnPeerUpdate.Add(func() { k.look.Reset(time.Second) })
	keeper.Store(k)
	return nil
}

func (k *mapKeeper) Shutdown() error {
	k.soon.Stop()
	k.look.Stop()
	keeper.CompareAndSwap(k, nil)
	return nil
}

// write keeps the map as it is now, unless it is the kept one itself.
func (k *mapKeeper) write() {
	defer guard("keep the map")
	k.mu.Lock()
	defer k.mu.Unlock()
	nm := k.b.NetMapWithPeers() // a copy
	if nm == nil || nm.Cached || !nm.SelfNode.Valid() || nm.HasCap(nodecap.DisableCacheNetworkMaps) {
		return
	}
	dir, err := k.b.ProfileMkdirAll(k.b.CurrentProfile().ID(), keptMapDir)
	if err != nil {
		return
	}
	self := nm.SelfNode.AsStruct()
	// The other machines look for this one at the relay it was at last, so that is where it has to begin.
	if st := k.b.StatusWithoutPeers(); st != nil && st.Self != nil {
		if home := regionOf(nm.DERPMap, st.Self.Relay); home != 0 {
			self.HomeDERP = home
		}
	}
	// With the attribute in it, the map stays until the control server's own is there.
	if self.CapMap == nil {
		self.CapMap = tailcfg.NodeCapMap{}
	}
	self.CapMap[nodecap.CacheNetworkMaps] = nil
	nm.SelfNode = self.View()
	if netmapcache.NewCache(netmapcache.FileStore(dir)).Store(context.Background(), nm) == nil {
		k.dir, k.home = dir, self.HomeDERP
	}
}

// check writes the map again when Tailscale has cleared it, or this node has moved to another relay ([relay]: its code).
func (k *mapKeeper) check(relay string) {
	defer guard("look after the map")
	k.mu.Lock()
	dir, home := k.dir, k.home
	k.mu.Unlock()
	if dir == "" {
		return // nothing written yet: [mapKeeper.soon] does that
	}
	_, err := netmapcache.FileStore(dir).Load(context.Background(), "self")
	if nm := k.b.NetMapNoPeers(); err != nil || (nm != nil && relay != "" && regionOf(nm.DERPMap, relay) != home) {
		k.write()
	}
}

func regionOf(m *tailcfg.DERPMap, code string) tailcfg.DERPRegionID {
	if m == nil || code == "" {
		return 0
	}
	for id, r := range m.Regions {
		if r != nil && r.RegionCode == code {
			return id
		}
	}
	return 0
}
