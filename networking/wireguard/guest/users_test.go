package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net"
	"testing"

	"github.com/vishvananda/netlink"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

const testOther = 10*uidsPerUser + testUID

// Add tables and dumps to the fake kernel. Dumps return copies in the shapes
// Linux reports, including loopback on IPv6 unreachable routes.
type usersFake struct {
	*fakeKernel
	devices       map[string]*wgtypes.Device
	denyRouteDel  func(*netlink.Route) bool
	denyLinkDel   bool
	interruptions int
	trace         func()
}

func newUsersFake(t *testing.T) *usersFake {
	return &usersFake{fakeKernel: fixtureKernel(t), devices: make(map[string]*wgtypes.Device)}
}

func (k *usersFake) RouteAdd(r *netlink.Route) error {
	err := k.fakeKernel.RouteAdd(r)
	if k.trace != nil {
		k.trace()
	}
	return err
}

func (k *usersFake) RouteDel(r *netlink.Route) error {
	if k.denyRouteDel != nil && k.denyRouteDel(r) {
		return unix.EBUSY
	}
	return k.fakeKernel.RouteDel(r)
}

func (k *usersFake) LinkDel(link netlink.Link) error {
	if k.denyLinkDel {
		return unix.EBUSY
	}
	if len(k.rules) != 8 {
		k.t.Fatal("removed a link without all guards")
	}
	return k.fakeKernel.LinkDel(link)
}

func (k *usersFake) RuleList(family int) ([]netlink.Rule, error) {
	if err := k.next(); err != nil {
		return nil, err
	}
	// netd's rules are unrelated and must be ignored.
	result := []netlink.Rule{{Family: family, Priority: 32000, Table: unix.RT_TABLE_MAIN}}
	for r := range k.rules {
		if r.Family == family {
			result = append(result, *r)
		}
	}
	if k.interruptions > 0 {
		k.interruptions--
		return result[:1], netlink.ErrDumpInterrupted
	}
	return result, nil
}

func (k *usersFake) RouteListFiltered(family int, filter *netlink.Route, mask uint64) ([]netlink.Route, error) {
	if mask != netlink.RT_FILTER_TABLE {
		k.t.Fatal("unexpected route filter")
	}
	if err := k.next(); err != nil {
		return nil, err
	}
	var result []netlink.Route
	for r := range k.routes {
		if r.Family != family || r.Table != filter.Table {
			continue
		}
		got := *r
		got.Protocol = unix.RTPROT_BOOT
		if family == unix.AF_INET6 {
			got.Scope = netlink.SCOPE_UNIVERSE
			if got.Type == unix.RTN_UNREACHABLE {
				got.LinkIndex = 1
			}
		}
		result = append(result, got)
	}
	return result, nil
}

func (k *usersFake) RouteGetWithOptions(dst net.IP, opts *netlink.RouteGetOptions) ([]netlink.Route, error) {
	if err := k.next(); err != nil {
		return nil, err
	}
	uid := *opts.UID
	if k.misroute == dst.String() && (uid == testUID || uid == testOther) {
		return []netlink.Route{{LinkIndex: 99, Type: unix.RTN_UNICAST}}, nil
	}
	for rule := range k.rules {
		if uid < rule.UIDRange.Start || uid > rule.UIDRange.End || !rule.Dst.Contains(dst) {
			continue
		}
		var best *netlink.Route
		for r := range k.routes {
			if r.Table == rule.Table && r.Dst.Contains(dst) && (best == nil || r.Priority < best.Priority) {
				best = r
			}
		}
		if best == nil {
			k.t.Fatal("rule has no unreachable fallback")
		}
		if best.Type == unix.RTN_UNREACHABLE {
			return nil, unix.EHOSTUNREACH
		}
		return []netlink.Route{*best}, nil
	}
	if k.outside != nil {
		return k.outside(dst, uid)
	}
	if dst.To4() == nil {
		return nil, unix.ENETUNREACH
	}
	return []netlink.Route{{LinkIndex: 3, Table: 1003, Type: unix.RTN_UNICAST}}, nil
}

func (k *usersFake) device(name string) (*wgtypes.Device, error) {
	if k.devices[name] == nil {
		return nil, unix.ENODEV
	}
	return k.devices[name], nil
}

func (k *usersFake) probe() *usersProbe {
	var configs [2]wgtypes.Config
	for i, t := range tunnels {
		var secret, peer wgtypes.Key
		secret[0], peer[0] = byte(i+1), byte(i+11)
		configs[i] = wgtypes.Config{PrivateKey: &secret, Peers: []wgtypes.PeerConfig{{PublicKey: peer,
			AllowedIPs: []net.IPNet{cidr(t.networks[0]), cidr(t.networks[1])}}}}
	}
	configure := func(name string, cfg wgtypes.Config) error {
		if err := k.next(); err != nil {
			return err
		}
		peer := cfg.Peers[0]
		k.devices[name] = &wgtypes.Device{Name: name, Type: wgtypes.LinuxKernel, PrivateKey: *cfg.PrivateKey,
			// The kernel need not preserve AllowedIPs order.
			Peers: []wgtypes.Peer{{PublicKey: peer.PublicKey, AllowedIPs: []net.IPNet{peer.AllowedIPs[1], peer.AllowedIPs[0]}}}}
		return nil
	}
	return newUsersProbe(k, configure, k.device, testUID, testOther, configs[0], configs[1])
}

func (k *usersFake) phase(name string) (string, error) {
	var out bytes.Buffer
	err := k.probe().run(name, &out)
	return out.String(), err
}

func (k *usersFake) must(name string) string {
	k.t.Helper()
	out, err := k.phase(name)
	if err != nil {
		k.t.Fatalf("%s: %v", name, err)
	}
	return out
}

func (k *usersFake) empty() bool {
	return len(k.links) == 0 && len(k.rules) == 0 && len(k.routes) == 0
}

// Return the peers each user can currently reach, without counting a step.
func (k *usersFake) access() [2][2]int {
	var result [2][2]int
	for r := range k.routes {
		if r.Type != unix.RTN_UNICAST {
			continue
		}
		for tunnel, t := range tunnels {
			if link := k.links[t.name]; link != nil && link.Attrs().Index == r.LinkIndex {
				result[r.Table-ownerTable][tunnel]++
			}
		}
	}
	return result
}

var (
	noAccess      = [2][2]int{}
	initialAccess = [2][2]int{{2, 0}, {0, 2}}
	swappedAccess = [2][2]int{{0, 2}, {2, 0}}
)

func TestUsersArguments(t *testing.T) {
	for _, phase := range []string{"users-init", "users-stats", "users-swap", "users-swapped", "users-cleanup"} {
		for _, n := range []string{"10", "99"} {
			if _, err := usersNumber(phase, n); err != nil {
				t.Fatal(err)
			}
		}
	}
	for _, n := range []string{"", "0", "9", "010", "+10", "-10", "1e1", "0x10", " 10", "100", "4294967306"} {
		if _, err := usersNumber("users-init", n); err == nil {
			t.Fatalf("accepted %q", n)
		}
	}
	if _, err := usersNumber("init", "10"); err == nil {
		t.Fatal("owner phase accepted a user")
	}
	prefix := "package:" + app + " uid:"
	if uid, err := packageUID(prefix+"1010197\n", 10); err != nil || uid != 1010197 {
		t.Fatal("secondary UID rejected")
	}
	for _, bad := range []string{"", prefix, prefix + "10197", prefix + "1110197", prefix + "1020000",
		prefix + "10197,1010197", "package:other uid:1010197"} {
		if _, err := packageUID(bad, 10); err == nil {
			t.Fatalf("accepted %q", bad)
		}
	}
}

func TestUsersAssignments(t *testing.T) {
	k := newUsersFake(t)
	k.interruptions = 2
	want := fmt.Sprintf("ready owner=%d other=%d\n", testUID, testOther)
	if out := k.must("users-init"); out != want {
		t.Fatalf("unexpected output %q", out)
	}
	if len(k.links) != 2 || len(k.rules) != 8 || len(k.routes) != 12 || k.access() != initialAccess {
		t.Fatal("unexpected initial assignment")
	}
	check := func(good, bad string) {
		t.Helper()
		var result []stats
		if err := json.Unmarshal([]byte(k.must(good)), &result); err != nil || len(result) != 2 ||
			result[0].ID != "a" || result[1].ID != "b" ||
			result[0].Index != k.links[tunnels[0].name].Attrs().Index || result[1].Index != k.links[tunnels[1].name].Attrs().Index {
			t.Fatal("unexpected stats")
		}
		if out, err := k.phase(bad); err == nil || out != "" {
			t.Fatal("stats accepted the other assignment")
		}
	}
	check("users-stats", "users-swapped")
	a, b := k.links[tunnels[0].name], k.links[tunnels[1].name]

	// While routes are added again, no UID may ever have its old peer, and
	// the first addition must follow removal of all four old routes.
	additions := 0
	k.trace = func() {
		additions++
		access := k.access()
		total := access[0][0] + access[0][1] + access[1][0] + access[1][1]
		if total != additions || access[0][0] != 0 || access[1][1] != 0 {
			t.Fatal("swap granted access before revoking both users")
		}
	}
	if out := k.must("users-swap"); out != "" || additions != 4 {
		t.Fatal("unexpected swap")
	}
	k.trace = nil
	if k.access() != swappedAccess || k.links[tunnels[0].name] != a || k.links[tunnels[1].name] != b {
		t.Fatal("swap changed links or has the wrong assignment")
	}
	check("users-swapped", "users-stats")
	if _, err := k.phase("users-swap"); err == nil || k.access() != swappedAccess {
		t.Fatal("repeated swap changed access")
	}
	for range 2 { // a retry after a lost reply is harmless
		if out := k.must("users-cleanup"); out != "" || !k.empty() {
			t.Fatal("incomplete cleanup")
		}
	}
}

func TestUsersSetupRollsBackEveryFailure(t *testing.T) {
	success := newUsersFake(t)
	success.must("users-init")
	for n := 1; n <= success.step; n++ {
		k := newUsersFake(t)
		k.failAt = n
		if out, err := k.phase("users-init"); err == nil || out != "" {
			t.Fatalf("missed fault %d", n)
		}
		if !k.empty() {
			t.Fatalf("incomplete rollback after fault %d", n)
		}
	}
}

func TestUsersSetupKeepsGuardsWithSurvivingLink(t *testing.T) {
	success := newUsersFake(t)
	success.must("users-init")
	k := newUsersFake(t)
	k.failAt, k.denyLinkDel = success.step, true
	if _, err := k.phase("users-init"); err == nil {
		t.Fatal("missed failure")
	}
	if len(k.links) != 2 || len(k.rules) != 8 || len(k.routes) != 8 || k.access() != noAccess {
		t.Fatal("released guards or left access after failed link removal")
	}
	k.denyLinkDel = false
	k.must("users-cleanup")
	if !k.empty() {
		t.Fatal("could not clean up retained setup")
	}
}

func TestUsersSwapFailsClosed(t *testing.T) {
	success := newUsersFake(t)
	success.must("users-init")
	success.step = 0
	success.must("users-swap")
	closed := false
	for n := 1; n <= success.step; n++ {
		k := newUsersFake(t)
		k.must("users-init")
		k.step, k.failAt = 0, n
		if _, err := k.phase("users-swap"); err == nil {
			t.Fatalf("missed fault %d", n)
		}
		switch k.access() {
		case initialAccess:
			if closed {
				t.Fatalf("old access restored after fault %d", n)
			}
		case noAccess:
			closed = true
		default:
			t.Fatalf("partial access after fault %d", n)
		}
		if len(k.rules) != 8 || len(k.links) != 2 {
			t.Fatalf("guards or links lost after fault %d", n)
		}
		k.must("users-cleanup")
		if !k.empty() {
			t.Fatalf("incomplete cleanup after fault %d", n)
		}
	}
	if !closed {
		t.Fatal("did not test a fault after revocation")
	}
}

func TestUsersSwapRemovesLinksIfRevocationFails(t *testing.T) {
	for _, user := range []int{0, 1} {
		k := newUsersFake(t)
		k.must("users-init")
		k.denyRouteDel = func(r *netlink.Route) bool {
			return r.Table == ownerTable+user && r.Family == unix.AF_INET6 && r.Type == unix.RTN_UNICAST
		}
		if _, err := k.phase("users-swap"); err == nil {
			t.Fatal("missed revocation failure")
		}
		if len(k.links) != 0 || len(k.rules) != 8 || len(k.routes) != 8 {
			t.Fatal("access remains or guards were released")
		}
		k.denyRouteDel = nil
		k.must("users-cleanup")
		if !k.empty() {
			t.Fatal("incomplete cleanup")
		}
	}
}

func TestUsersConflictsAreNeverRemoved(t *testing.T) {
	foreignRule := func(id, preference int) *netlink.Rule {
		r := guard("198.51.100.0/24", 1000, id).rule
		r.Priority = preference
		return r
	}
	for name, add := range map[string]func(*usersFake){
		"owner experiment rule": func(k *usersFake) { k.rules[guard("10.73.1.0/24", testUID, table).rule] = true },
		"owner table rule":      func(k *usersFake) { k.rules[foreignRule(ownerTable, 5)] = true },
		"other table rule":      func(k *usersFake) { k.rules[foreignRule(otherTable, 5)] = true },
		"same priority rule":    func(k *usersFake) { k.rules[foreignRule(1003, priority)] = true },
		"foreign route":         func(k *usersFake) { k.routes[guard("198.51.100.0/24", 1000, otherTable).block] = true },
	} {
		t.Run(name, func(t *testing.T) {
			k := newUsersFake(t)
			add(k)
			if _, err := k.phase("users-init"); err == nil || len(k.links) != 0 || len(k.rules)+len(k.routes) != 1 {
				t.Fatal("setup changed or accepted a conflict")
			}
			k = newUsersFake(t)
			k.must("users-init")
			add(k)
			for _, phase := range []string{"users-stats", "users-swap", "users-cleanup"} {
				if _, err := k.phase(phase); err == nil {
					t.Fatalf("%s accepted a conflict", phase)
				}
			}
			if len(k.links) != 2 || len(k.rules)+len(k.routes) != 21 || k.access() != initialAccess {
				t.Fatal("changed resources despite a conflict")
			}
		})
	}
}

func TestUsersCleanupRequiresVerifiedLinks(t *testing.T) {
	for name, change := range map[string]func(*wgtypes.Device){
		"key":      func(d *wgtypes.Device) { d.PrivateKey[5] ^= 1 },
		"peer":     func(d *wgtypes.Device) { d.Peers[0].PublicKey[5] ^= 1 },
		"networks": func(d *wgtypes.Device) { d.Peers[0].AllowedIPs[0] = cidr("0.0.0.0/0") },
	} {
		k := newUsersFake(t)
		k.must("users-init")
		change(k.devices[tunnels[1].name])
		if _, err := k.phase("users-cleanup"); err == nil || len(k.links) != 2 || len(k.rules) != 8 || len(k.routes) != 12 {
			t.Fatalf("cleanup changed an unverified setup: %s", name)
		}
	}
}

func TestUsersCleanupFailuresKeepGuards(t *testing.T) {
	k := newUsersFake(t)
	k.must("users-init")
	k.denyLinkDel = true
	if _, err := k.phase("users-cleanup"); err == nil || len(k.rules) != 8 || len(k.links) != 2 {
		t.Fatal("released guards before links were removed")
	}
	k.denyLinkDel = false
	k.failRuleDel = unix.AF_INET6
	if _, err := k.phase("users-cleanup"); err == nil || len(k.links) != 0 || len(k.rules) != 4 || len(k.routes) != 4 {
		t.Fatal("did not retain the fallback of each failed rule")
	}
	k.failRuleDel = 0
	k.must("users-cleanup")
	if !k.empty() {
		t.Fatal("cleanup retry failed")
	}
}

func TestUsersRejectWrongRoutes(t *testing.T) {
	for _, addresses := range peerAddresses {
		for _, address := range addresses {
			k := newUsersFake(t)
			k.must("users-init")
			k.misroute = address
			if _, err := k.phase("users-stats"); err == nil {
				t.Fatalf("accepted wrong route to %s", address)
			}
		}
	}
	for _, captured := range []uint32{testUID ^ 1, testOther ^ 1, 2000, 10*uidsPerUser + 2000, testOther + uidsPerUser} {
		k := newUsersFake(t)
		k.must("users-init")
		k.outside = func(_ net.IP, uid uint32) ([]netlink.Route, error) {
			if uid == captured {
				return []netlink.Route{{LinkIndex: k.links[tunnels[0].name].Attrs().Index, Type: unix.RTN_UNICAST}}, nil
			}
			return nil, unix.ENETUNREACH
		}
		if _, err := k.phase("users-stats"); err == nil {
			t.Fatalf("UID %d was captured", captured)
		}
	}
}
