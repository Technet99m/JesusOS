package main

import (
	"net"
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
	t            *testing.T
	step, failAt int
	routes       map[*netlink.Route]bool
	rules        map[*netlink.Rule]bool
	links        map[string]netlink.Link
	misroute     string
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
	if !k.routes[r] {
		k.t.Fatal("removed foreign route")
	}
	delete(k.routes, r)
	return nil
}

func (k *fakeKernel) RuleAdd(r *netlink.Rule) error {
	if err := k.next(); err != nil {
		return err
	}
	k.rules[r] = true
	return nil
}

func (k *fakeKernel) RuleDel(r *netlink.Rule) error {
	if !k.rules[r] {
		k.t.Fatal("removed foreign rule")
	}
	delete(k.rules, r)
	return nil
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
		return nil, unix.ENODEV
	}
	return k.links[name], nil
}

func (k *fakeKernel) AddrAdd(netlink.Link, *netlink.Addr) error { return k.next() }
func (k *fakeKernel) LinkSetUp(netlink.Link) error              { return k.next() }

func (k *fakeKernel) RouteGetWithOptions(dst net.IP, opts *netlink.RouteGetOptions) ([]netlink.Route, error) {
	if opts == nil || opts.UID == nil || *opts.UID != testUID {
		k.t.Fatal("missing probe UID")
	}
	if err := k.next(); err != nil {
		return nil, err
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
