package main

import (
	"net"
	"reflect"
	"strings"
	"testing"

	"github.com/vishvananda/netlink"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

const testUID = 10999

// Fail one setup operation at a time, including lookups after successful adds.
// Deletes must match a resource the fake kernel actually accepted.
type fakeKernel struct {
	t                         *testing.T
	step, failAt              int
	routes                    map[*netlink.Route]bool
	rules                     map[*netlink.Rule]bool
	links                     map[string]netlink.Link
	misroute                  string
	outside                   func(net.IP, uint32) ([]netlink.Route, error)
	failRuleDel, failBlockDel int
}

func fixtureKernel(t *testing.T) *fakeKernel {
	return &fakeKernel{t: t, routes: make(map[*netlink.Route]bool),
		rules: make(map[*netlink.Rule]bool), links: make(map[string]netlink.Link)}
}

func (k *fakeKernel) next() error {
	k.step++
	if k.step == k.failAt {
		return unix.EEXIST
	}
	return nil
}

func (k *fakeKernel) RouteAdd(r *netlink.Route) error {
	if err := k.next(); err != nil {
		return err
	}
	k.routes[r] = true
	return nil
}

func (k *fakeKernel) RouteDel(r *netlink.Route) error {
	for existing := range k.routes {
		if reflect.DeepEqual(existing, r) {
			if r.Family == k.failBlockDel {
				return unix.EBUSY
			}
			delete(k.routes, existing)
			return nil
		}
	}
	k.t.Fatal("removed foreign route")
	return unix.ENOENT
}

func (k *fakeKernel) RuleAdd(r *netlink.Rule) error {
	if err := k.next(); err != nil {
		return err
	}
	k.rules[r] = true
	return nil
}

func (k *fakeKernel) RuleDel(r *netlink.Rule) error {
	for existing := range k.rules {
		if reflect.DeepEqual(existing, r) {
			if r.Family == k.failRuleDel {
				return unix.EBUSY
			}
			delete(k.rules, existing)
			return nil
		}
	}
	k.t.Fatal("removed foreign rule")
	return unix.ENOENT
}

func (k *fakeKernel) LinkAdd(link netlink.Link) error {
	if err := k.next(); err != nil {
		return err
	}
	name := link.Attrs().Name
	if k.links[name] != nil {
		return unix.EEXIST
	}
	if link.Attrs().Index < 65536 {
		k.t.Fatal("expected an explicit high interface index")
	}
	for _, existing := range k.links {
		if existing.Attrs().Index == link.Attrs().Index {
			return unix.EEXIST
		}
	}
	k.links[name] = link
	return nil
}

func (k *fakeKernel) LinkDel(link netlink.Link) error {
	name := link.Attrs().Name
	if k.links[name] != link {
		k.t.Fatal("removed foreign link")
	}
	delete(k.links, name)
	for r := range k.routes {
		if r.LinkIndex == link.Attrs().Index {
			delete(k.routes, r)
		}
	}
	return nil
}

func (k *fakeKernel) LinkByName(name string) (netlink.Link, error) {
	if err := k.next(); err != nil {
		return nil, err
	}
	if k.links[name] == nil {
		return nil, netlink.LinkNotFoundError{}
	}
	return k.links[name], nil
}

func (k *fakeKernel) AddrAdd(netlink.Link, *netlink.Addr) error { return k.next() }
func (k *fakeKernel) LinkSetUp(netlink.Link) error              { return k.next() }

func (k *fakeKernel) RouteGetWithOptions(dst net.IP, opts *netlink.RouteGetOptions) ([]netlink.Route, error) {
	if opts == nil || opts.UID == nil {
		k.t.Fatal("missing probe UID")
	}
	if err := k.next(); err != nil {
		return nil, err
	}
	uid := *opts.UID
	captured := false
	for rule := range k.rules {
		if rule.UIDRange.Start <= uid && uid <= rule.UIDRange.End && rule.Dst.Contains(dst) {
			captured = true
			break
		}
	}
	if !captured {
		if uid == testUID {
			k.t.Fatal("probe UID escaped the test table")
		}
		if k.outside != nil {
			return k.outside(dst, uid)
		}
		if dst.To4() == nil {
			return nil, unix.ENETUNREACH
		}
		return []netlink.Route{{LinkIndex: 3}}, nil
	}
	if k.misroute == dst.String() {
		return []netlink.Route{{LinkIndex: 99}}, nil
	}
	best := -1
	var route netlink.Route
	for r := range k.routes {
		bits, _ := r.Dst.Mask.Size()
		if r.Dst.Contains(dst) && (bits > best || bits == best && r.Priority < route.Priority) {
			best, route = bits, *r
		}
	}
	if best == -1 {
		return nil, unix.ENETUNREACH
	}
	return []netlink.Route{route}, nil
}

func (k *fakeKernel) activate(init bool) error {
	p := probe{kernel: k, configure: func(string, wgtypes.Config) error { return k.next() }}
	b := tunnels[1]
	b.networks = []string{"0.0.0.0/0", "::/0"}
	return p.activate(testUID, tunnels[0], b, wgtypes.Config{}, wgtypes.Config{}, init)
}

func (k *fakeKernel) removeA() {
	if err := k.activate(true); err != nil {
		k.t.Fatal(err)
	}
	if err := k.LinkDel(k.links[tunnels[0].name]); err != nil {
		k.t.Fatal(err)
	}
	k.step = 0
}

func TestRollbackEverySetupFailure(t *testing.T) {
	for _, init := range []bool{true, false} {
		success := fixtureKernel(t)
		if !init {
			success.removeA()
		}
		if err := success.activate(init); err != nil {
			t.Fatal(err)
		}
		if len(success.links) != 2 || len(success.rules) != 4 || len(success.routes) != 8 {
			t.Fatal("incomplete successful setup")
		}
		for n := 1; n <= success.step; n++ {
			k := fixtureKernel(t)
			if !init {
				k.removeA()
			}
			b := k.links[tunnels[1].name]
			rules, routes, links := len(k.rules), len(k.routes), len(k.links)
			k.failAt = n
			if err := k.activate(init); err == nil {
				t.Fatalf("init=%t failed to detect fault %d", init, n)
			}
			if len(k.rules) != rules || len(k.routes) != routes || len(k.links) != links || k.links[tunnels[1].name] != b {
				t.Fatalf("init=%t rollback failed at step %d", init, n)
			}
		}
	}
}

func TestRollbackPreservesForeignInterface(t *testing.T) {
	for _, replacement := range []bool{false, true} {
		k := fixtureKernel(t)
		name := tunnels[0].name
		other := &netlink.GenericLink{LinkType: "wireguard", LinkAttrs: netlink.LinkAttrs{Name: name, Index: 2}}
		if !replacement {
			k.links[name] = other
		}
		p := probe{kernel: k, configure: func(current string, _ wgtypes.Config) error {
			if current == name {
				k.links[name] = other
				return unix.EIO
			}
			return nil
		}}
		b := tunnels[1]
		b.networks = []string{"0.0.0.0/0", "::/0"}
		err := p.activate(testUID, tunnels[0], b, wgtypes.Config{}, wgtypes.Config{}, true)
		if err == nil || len(k.links) != 1 || k.links[name] != other || len(k.routes) != 0 || len(k.rules) != 0 {
			t.Fatalf("foreign interface mishandled (replacement=%t)", replacement)
		}
		if replacement && !strings.Contains(err.Error(), "rollback link failed") {
			t.Fatal("unsafe rollback was not reported")
		}
	}
}

func TestDefaultRouteProofWithAndWithoutA(t *testing.T) {
	for _, target := range []string{"192.0.2.1", "2001:db8::1"} {
		k := fixtureKernel(t)
		if err := k.activate(true); err != nil {
			t.Fatal(err)
		}
		p := probe{kernel: k}
		k.misroute = target
		if err := p.lookup(testUID, tunnels[0].name, tunnels[1].name); err == nil || !strings.Contains(err.Error(), target) {
			t.Errorf("missed wrong default for %s while A was up", target)
		}
		if err := k.LinkDel(k.links[tunnels[0].name]); err != nil {
			t.Fatal(err)
		}
		if err := p.lookup(testUID, "", tunnels[1].name); err == nil || !strings.Contains(err.Error(), target) {
			t.Errorf("missed wrong default for %s after removing A", target)
		}
	}
}

func TestRestartDefaultPreservesSplit(t *testing.T) {
	for fail := 0; ; fail++ {
		k := fixtureKernel(t)
		if err := k.activate(true); err != nil {
			t.Fatal(err)
		}
		a, b := tunnels[0], tunnels[1]
		b.networks = []string{"0.0.0.0/0", "::/0"}
		original := k.links[a.name]
		if err := k.LinkDel(k.links[b.name]); err != nil {
			t.Fatal(err)
		}
		p := probe{kernel: k, configure: func(string, wgtypes.Config) error { return k.next() }}
		k.step, k.failAt = 0, fail
		err := p.restartDefault(testUID, a, b, wgtypes.Config{})
		if k.links[a.name] != original || len(k.rules) != 4 {
			t.Fatal("disturbed split tunnel or reservations")
		}
		if fail == 0 || fail > k.step {
			if err != nil || len(k.routes) != 8 || len(k.links) != 2 {
				t.Fatal("default did not recover", err)
			}
			if fail > k.step {
				break
			}
		} else if err == nil || len(k.routes) != 6 || len(k.links) != 1 {
			t.Fatalf("default rollback failed at step %d", fail)
		}
	}
}

type lookupFailure struct {
	kernel
	err error
}

func (k lookupFailure) LinkByName(string) (netlink.Link, error) {
	return nil, k.err
}

func TestCleanupAfterLostResponse(t *testing.T) {
	a := tunnels[0]
	notFound := netlink.LinkNotFoundError{}
	for _, failure := range []error{notFound, unix.EPERM, unix.EIO} {
		p := probe{kernel: lookupFailure{err: failure}}
		if p.stop(a, nil, wgtypes.Config{}, false) == nil {
			t.Fatal("normal stop accepted a missing interface")
		}
		err := p.stop(a, nil, wgtypes.Config{}, true)
		if (err == nil) != (failure == notFound) {
			t.Fatal("cleanup did not distinguish missing from unverified")
		}
	}
	k := fixtureKernel(t)
	if err := k.activate(true); err != nil {
		t.Fatal(err)
	}
	p := probe{kernel: k}
	var secret, peer wgtypes.Key
	secret[0], peer[0] = 1, 2
	cfg := wgtypes.Config{PrivateKey: &secret, Peers: []wgtypes.PeerConfig{{PublicKey: peer}}}
	d := &wgtypes.Device{Name: a.name, Type: wgtypes.LinuxKernel, Peers: []wgtypes.Peer{{PublicKey: peer}}}
	lookup := func(string) (*wgtypes.Device, error) { return d, nil }
	if p.stop(a, lookup, cfg, true) == nil || len(k.links) != 2 {
		t.Fatal("removed foreign link")
	}
	d.PrivateKey = secret
	if p.stop(a, lookup, cfg, true) != nil || len(k.links) != 1 || len(k.rules) != 4 {
		t.Fatal("lost restart response left our link up or released reservations")
	}
}

func TestRulesAreExactAndOnlyMatchTheProbeUID(t *testing.T) {
	k := fixtureKernel(t)
	if err := k.activate(true); err != nil {
		t.Fatal(err)
	}
	want := map[string]int{
		"10.73.1.0/24": unix.AF_INET, "fd73:1::/64": unix.AF_INET6,
		"0.0.0.0/0": unix.AF_INET, "::/0": unix.AF_INET6,
	}
	for rule := range k.rules {
		dst := rule.Dst.String()
		family, ok := want[dst]
		if !ok || rule.Family != family || rule.Table != 57731 || rule.Priority != 13901 ||
			rule.Invert || rule.UIDRange == nil || rule.UIDRange.Start != testUID || rule.UIDRange.End != testUID {
			t.Fatalf("unexpected rule for %s", dst)
		}
		delete(want, dst)
	}
	if len(want) != 0 {
		t.Fatal("missing probe rules")
	}
}

func TestControlUIDsNeverUseAnyActiveTunnel(t *testing.T) {
	for _, missing := range []string{"", "a", "b"} {
		k := fixtureKernel(t)
		if err := k.activate(true); err != nil {
			t.Fatal(err)
		}
		a, b := tunnels[0].name, tunnels[1].name
		for _, tun := range tunnels {
			if tun.id == missing {
				if err := k.LinkDel(k.links[tun.name]); err != nil {
					t.Fatal(err)
				}
				if tun.id == "a" {
					a = ""
				} else {
					b = ""
				}
			}
		}
		p := probe{kernel: k}
		for _, target := range []string{"10.73.1.1", "fd73:1::1", "10.73.2.1", "fd73:2::1", "192.0.2.1", "2001:db8::1"} {
			for _, control := range []uint32{10998, 2000} {
				for _, link := range k.links {
					k.outside = func(dst net.IP, uid uint32) ([]netlink.Route, error) {
						if uid == control && dst.String() == target {
							return []netlink.Route{{LinkIndex: link.Attrs().Index}}, nil
						}
						return nil, unix.ENETUNREACH
					}
					if err := p.lookup(testUID, a, b); err == nil || !strings.Contains(err.Error(), target) {
						t.Fatalf("missed capture of %d on %s for %s", control, link.Attrs().Name, target)
					}
				}
			}
		}
	}
}

func TestControlLookupRequiresARealAnswer(t *testing.T) {
	k := fixtureKernel(t)
	if err := k.activate(true); err != nil {
		t.Fatal(err)
	}
	p := probe{kernel: k}
	for _, tc := range []struct {
		routes []netlink.Route
		err    error
		valid  bool
	}{
		{nil, unix.EHOSTUNREACH, true}, {nil, unix.ENETUNREACH, true},
		{[]netlink.Route{{Type: unix.RTN_UNREACHABLE}}, nil, true},
		{[]netlink.Route{{LinkIndex: 3}}, nil, true},
		{nil, unix.EIO, false}, {nil, unix.EPERM, false}, {nil, nil, false},
		{[]netlink.Route{{LinkIndex: 3, Table: table}}, nil, false},
		{[]netlink.Route{{Type: unix.RTN_UNREACHABLE, Table: table}}, nil, false},
		{[]netlink.Route{{LinkIndex: 3, MultiPath: []*netlink.NexthopInfo{{LinkIndex: 4}}}}, nil, false},
		{[]netlink.Route{{LinkIndex: 3}, {LinkIndex: 4}}, nil, false},
	} {
		k.outside = func(net.IP, uint32) ([]netlink.Route, error) { return tc.routes, tc.err }
		if err := p.lookup(testUID, tunnels[0].name, tunnels[1].name); (err == nil) != tc.valid {
			t.Errorf("unexpected control lookup result for %v, %v", tc.routes, tc.err)
		}
	}
}

func TestReleaseAllFamiliesAndPreserveFailedRuleBlock(t *testing.T) {
	for _, rollback := range []bool{false, true} {
		for _, secondFailure := range []bool{false, true} {
			k := fixtureKernel(t)
			p := probe{kernel: k}
			if err := p.reserve(tunnels[0], testUID, false); err != nil {
				t.Fatal(err)
			}
			k.failRuleDel = unix.AF_INET
			if secondFailure {
				k.failBlockDel = unix.AF_INET6
			}
			var err error
			if rollback {
				err = p.rollback()
			} else {
				err = p.reserve(tunnels[0], testUID, true)
			}
			if err == nil || !strings.Contains(err.Error(), "release rule failed for 10.73.1.0/24") ||
				strings.Contains(err.Error(), "release block failed for fd73:1::/64") != secondFailure {
				t.Fatalf("incomplete cleanup error: %v", err)
			}
			if len(k.rules) != 1 {
				t.Fatal("IPv6 rule not removed")
			}
			for rule := range k.rules {
				if rule.Family != unix.AF_INET {
					t.Fatal("wrong rule retained")
				}
			}
			want := 1
			if secondFailure {
				want++
			}
			if len(k.routes) != want {
				t.Fatal("incorrect remaining block count")
			}
			for r := range k.routes {
				if !secondFailure && r.Family != unix.AF_INET {
					t.Fatal("lost IPv4 fallback")
				}
			}
		}
	}
}

type uncertainAbsence struct {
	kernel
	missing string
}

func (k uncertainAbsence) LinkByName(name string) (netlink.Link, error) {
	if name == k.missing {
		return nil, unix.EPERM
	}
	return k.kernel.LinkByName(name)
}

func TestStatsRequireBothFixtureKeysAndDefiniteAbsence(t *testing.T) {
	for i, tun := range tunnels {
		k := fixtureKernel(t)
		if err := k.activate(true); err != nil {
			t.Fatal(err)
		}
		var cfg [2]wgtypes.Config
		devices := map[string]*wgtypes.Device{}
		for j, active := range tunnels {
			secret, peer := wgtypes.Key{byte(1 + j)}, wgtypes.Key{byte(11 + j)}
			cfg[j] = wgtypes.Config{PrivateKey: &secret, Peers: []wgtypes.PeerConfig{{PublicKey: peer}}}
			devices[active.name] = &wgtypes.Device{Name: active.name, Type: wgtypes.LinuxKernel,
				PrivateKey: secret, Peers: []wgtypes.Peer{{PublicKey: peer}}}
		}
		read := func(name string) (*wgtypes.Device, error) { return devices[name], nil }
		p := probe{kernel: k}
		stats, err := p.counters(testUID, "stats", read, cfg[0], cfg[1])
		if err != nil || len(stats) != 2 || stats[i].Index != k.links[tun.name].Attrs().Index || stats[i].ID != tun.id {
			t.Fatal("missing verified counters")
		}
		d := devices[tun.name]
		for _, key := range []*wgtypes.Key{&d.PrivateKey, &d.Peers[0].PublicKey} {
			key[0]++
			if rows, err := p.counters(testUID, "stats", read, cfg[0], cfg[1]); err == nil || rows != nil {
				t.Fatal("reported counters from unexpected device")
			}
			key[0]--
		}
		phase := "stats-" + tunnels[1-i].id
		if _, err := p.counters(testUID, phase, read, cfg[0], cfg[1]); err == nil {
			t.Fatal("accepted unexpected active link")
		}
		if err := k.LinkDel(k.links[tun.name]); err != nil {
			t.Fatal(err)
		}
		if _, err := p.counters(testUID, "stats", read, cfg[0], cfg[1]); err == nil {
			t.Fatal("accepted missing active link")
		}
		if rows, err := p.counters(testUID, phase, read, cfg[0], cfg[1]); err != nil || len(rows) != 1 || rows[0].ID != tunnels[1-i].id {
			t.Fatal("rejected definitely missing stopped link")
		}
		p.kernel = uncertainAbsence{kernel: k, missing: tun.name}
		if _, err := p.counters(testUID, phase, read, cfg[0], cfg[1]); err == nil {
			t.Fatal("accepted unverified stopped link")
		}
	}
}
