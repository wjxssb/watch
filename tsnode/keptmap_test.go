package tsnode

import (
	"context"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"tailscale.com/ipn/ipnlocal/netmapcache"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/tailcfg/nodecap"
	"tailscale.com/tstest/integration/testcontrol"
)

type quietHost struct{}

func (quietHost) Interfaces() string    { return "lo 1 65536 true false true false false|127.0.0.1/8" }
func (quietHost) BindSocket(int32) bool { return true }
func (quietHost) OnState(string)        {}
func (quietHost) Log(string)            {}

func within(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); !ok(); time.Sleep(50 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("never came about: " + what)
		}
	}
}

// testControl is a control server of the test's own, for nodes that reach each other on this machine.
func testControl(t *testing.T) *testcontrol.Server {
	t.Setenv("TMPDIR", os.Getenv("TMPDIR")) // Start sets it to a folder that goes with the test
	stun, _ := stuntest.Serve(t)
	control := &testcontrol.Server{Logf: func(string, ...any) {}, DERPMap: &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{
		7: {RegionID: 7, RegionCode: "test", Nodes: []*tailcfg.DERPNode{{
			Name: "7a", RegionID: 7, HostName: "127.0.0.1", IPv4: "127.0.0.1", STUNPort: stun.Port, STUNTestIP: "127.0.0.1", DERPPort: 1,
		}}},
	}}}
	control.HTTPTestServer = httptest.NewUnstartedServer(control)
	control.HTTPTestServer.Start()
	was := controlURL
	controlURL = control.HTTPTestServer.URL
	t.Cleanup(func() { controlURL = was })
	return control
}

// The map is kept though the control server never asks for it, is there again after Tailscale has cleared it, and is
// what the next start begins with while no control server answers.
func TestTheNextStartBeginsWithTheMapOfTheLast(t *testing.T) {
	control := testControl(t)
	dir := t.TempDir()
	if err := Start(dir, "watch-test", "", "", quietHost{}); err != nil {
		t.Fatal(err)
	}
	kept := func() string {
		found, _ := filepath.Glob(filepath.Join(dir, "profile-data", "*", keptMapDir))
		if len(found) == 0 {
			return ""
		}
		return found[0]
	}
	load := func() bool {
		if kept() == "" {
			return false
		}
		nm, err := netmapcache.NewCache(netmapcache.FileStore(kept())).Load(context.Background())
		return err == nil && nm.HasCap(nodecap.CacheNetworkMaps) && nm.DERPMap != nil && len(nm.DERPMap.Regions) == 1
	}
	within(t, "the map is written", load)
	if err := netmapcache.FileStore(kept()).Clear(context.Background()); err != nil {
		t.Fatal(err)
	}
	keeper.Load().check("")
	if !load() {
		t.Fatal("cleared, and not written again")
	}
	Stop()
	if !load() {
		t.Fatal("gone with the node")
	}

	control.HTTPTestServer.CloseClientConnections()
	control.HTTPTestServer.Close()
	if err := Start(dir, "watch-test", "", "", quietHost{}); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	within(t, "the network is known without the control server", func() bool {
		nm := keeper.Load().b.NetMapNoPeers()
		return nm != nil && nm.Cached && nm.SelfNode.Addresses().Len() > 0
	})
	if entries, _ := os.ReadDir(kept()); len(entries) == 0 {
		t.Fatal("cleared before the control server's own map was there")
	}
}
