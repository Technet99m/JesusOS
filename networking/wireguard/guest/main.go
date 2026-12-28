// Guest-only acceptance probe. Never install this userdebug helper in a product.
package main

import (
	"bytes"
	"crypto/rand"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"

	"github.com/vishvananda/netlink"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/wgctrl"
	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

const app = "org.jesusos.wgprobe"
const table = 57731
const priority = 13901
const uidsPerUser = 100000

type tunnel struct {
	id                  string
	name                string
	addresses, networks []string
}

var tunnels = []tunnel{
	{"a", "joswga", []string{"10.73.1.2/32", "fd73:1::2/128"}, []string{"10.73.1.0/24", "fd73:1::/64"}},
	{"b", "joswgb", []string{"10.73.2.2/32", "fd73:2::2/128"}, []string{"10.73.2.0/24", "fd73:2::/64"}},
}

func guestUID() (uint32, error) {
	prop := func(name string) string {
		v, _ := exec.Command("/system/bin/getprop", name).Output()
		return strings.TrimSpace(string(v))
	}
	if os.Getuid() != 0 || prop("ro.boot.qemu") != "1" || prop("ro.build.type") != "userdebug" || prop("ro.product.device") != "emu64x" {
		return 0, errors.New("requires the dedicated userdebug emulator")
	}
	return installedUID(0)
}

func installedUID(user uint32) (uint32, error) {
	out, err := exec.Command("/system/bin/pm", "list", "packages", "-U", "--user", strconv.FormatUint(uint64(user), 10), app).Output()
	if err != nil {
		return 0, errors.New("missing probe")
	}
	return packageUID(string(out), user)
}

func packageUID(out string, user uint32) (uint32, error) {
	value, ok := strings.CutPrefix(out, "package:"+app+" uid:")
	if !ok {
		return 0, errors.New("missing probe")
	}
	u, err := strconv.ParseUint(strings.TrimSpace(value), 10, 32)
	base := uint64(user) * uidsPerUser
	if err != nil || u < base+10000 || u > base+19999 {
		return 0, errors.New("unexpected probe UID")
	}
	return uint32(u), nil
}

func cidr(s string) net.IPNet {
	_, n, err := net.ParseCIDR(s)
	if err != nil {
		panic("invalid fixture prefix")
	}
	return *n
}

// Accept only the two fixed peer fixtures. Do not log input, keys or library errors.
func (t tunnel) config(data []byte) (wgtypes.Config, error) {
	invalid := errors.New("unexpected fixture")
	var zero wgtypes.Config
	fields := map[string]string{}
	section := ""
	if len(data) > 2048 {
		return zero, invalid
	}
	for _, line := range strings.Split(string(data), "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if line == "[Interface]" || line == "[Peer]" {
			section = line
			continue
		}
		name, v, ok := strings.Cut(line, "=")
		k := section + strings.TrimSpace(name)
		if !ok || fields[k] != "" || strings.TrimSpace(v) == "" {
			return zero, invalid
		}
		fields[k] = strings.TrimSpace(v)
	}
	if len(fields) != 7 || fields["[Interface]Address"] != strings.Join(t.addresses, ", ") ||
		fields["[Interface]MTU"] != "1280" || fields["[Peer]AllowedIPs"] != strings.Join(t.networks, ", ") ||
		fields["[Peer]PersistentKeepalive"] != "5" {
		return zero, invalid
	}
	ep, err := netip.ParseAddrPort(fields["[Peer]Endpoint"])
	if err != nil || ep.Addr() != netip.MustParseAddr("10.0.2.2") || ep.Port() < 1024 {
		return zero, invalid
	}
	key, err := wgtypes.ParseKey(fields["[Interface]PrivateKey"])
	if err != nil || key == (wgtypes.Key{}) {
		return zero, invalid
	}
	pub, err := wgtypes.ParseKey(fields["[Peer]PublicKey"])
	if err != nil || pub == (wgtypes.Key{}) {
		return zero, invalid
	}
	keep := 5 * time.Second
	return wgtypes.Config{PrivateKey: &key, ReplacePeers: true, Peers: []wgtypes.PeerConfig{{
		PublicKey: pub, Endpoint: net.UDPAddrFromAddrPort(ep), PersistentKeepaliveInterval: &keep,
		AllowedIPs: []net.IPNet{cidr(t.networks[0]), cidr(t.networks[1])},
	}}}, nil
}

// The zero-value netlink.Handle implements these operations. Tests supply an
// in-memory kernel so even failed setup paths never modify the host.
type kernel interface {
	RouteAdd(*netlink.Route) error
	RouteDel(*netlink.Route) error
	RuleAdd(*netlink.Rule) error
	RuleDel(*netlink.Rule) error
	LinkAdd(netlink.Link) error
	LinkByName(string) (netlink.Link, error)
	LinkDel(netlink.Link) error
	AddrAdd(netlink.Link, *netlink.Addr) error
	LinkSetUp(netlink.Link) error
	RouteGetWithOptions(net.IP, *netlink.RouteGetOptions) ([]netlink.Route, error)
}

type probe struct {
	kernel
	configure func(string, wgtypes.Config) error
	// Journal only acknowledged, exclusive adds by this invocation. Deleting
	// each new link also removes its addresses and link-scoped routes.
	links        []netlink.Link
	reservations []reservation
}

type reservation struct {
	block *netlink.Route
	rule  *netlink.Rule // nil if only the fallback has been created
}

func (p *probe) release(r reservation) error {
	if r.rule != nil && p.RuleDel(r.rule) != nil {
		// The UID may still match this rule. Never expose a less specific route.
		return fmt.Errorf("release rule failed for %s", r.block.Dst)
	}
	if p.RouteDel(r.block) != nil {
		return fmt.Errorf("release block failed for %s", r.block.Dst)
	}
	return nil
}

func (p *probe) ownedLink(created netlink.Link) (netlink.Link, error) {
	attrs := created.Attrs()
	link, err := p.LinkByName(attrs.Name)
	if err != nil {
		return nil, errors.New("cannot look up new test interface")
	}
	if link.Type() != "wireguard" {
		return nil, errors.New("unexpected link type")
	}
	if link.Attrs().Name != attrs.Name || attrs.Index <= 0 || link.Attrs().Index != attrs.Index {
		return nil, errors.New("interface index changed")
	}
	return link, nil
}

func (p *probe) rollback() error {
	var result error
	// Drop both links before releasing any fail-closed reservation.
	for _, created := range p.links {
		link, err := p.ownedLink(created)
		if err != nil || p.LinkDel(link) != nil {
			result = errors.Join(result, errors.New("rollback link failed"))
		}
	}
	for _, r := range p.reservations {
		result = errors.Join(result, p.release(r))
	}
	return result
}

// Build one destination's unreachable fallback and its exact UID rule.
func guard(network string, uid uint32, table int) reservation {
	dst := cidr(network)
	family := unix.AF_INET
	if dst.IP.To4() == nil {
		family = unix.AF_INET6
	}
	r := netlink.NewRule()
	r.Family = family
	r.UIDRange = netlink.NewRuleUIDRange(uid, uid)
	r.Dst = &dst
	r.Table = table
	r.Priority = priority
	return reservation{block: &netlink.Route{Dst: &dst, Table: table, Family: family,
		Priority: 32000, Type: unix.RTN_UNREACHABLE}, rule: r}
}

// Install an unreachable fallback before attaching the app's per-prefix rules.
// Neither a lost handshake nor removing an interface may send traffic to the LAN.
func (p *probe) reserve(t tunnel, uid uint32, remove bool) error {
	var result error
	for _, network := range t.networks {
		g := guard(network, uid, table)
		if remove {
			result = errors.Join(result, p.release(g))
			continue
		}
		if err := p.RouteAdd(g.block); err != nil {
			return fmt.Errorf("reserve route: %w", err)
		}
		p.reservations = append(p.reservations, reservation{block: g.block})
		if err := p.RuleAdd(g.rule); err != nil {
			return fmt.Errorf("reserve rule: %w", err)
		}
		p.reservations[len(p.reservations)-1].rule = g.rule
	}
	return result
}

func (p *probe) start(t tunnel, cfg wgtypes.Config) error {
	attrs := netlink.NewLinkAttrs()
	attrs.Name = t.name
	attrs.MTU = 1280
	// Android's emulator kernel ignores IFLA_IFALIAS on link creation.
	// Request a random positive ifindex atomically with the exclusive add.
	// Refuse rollback if a name has been reused with a different index.
	var nonce [4]byte
	rand.Read(nonce[:])
	attrs.Index = 65536 + int(binary.BigEndian.Uint32(nonce[:])&0x3fffffff)
	created := &netlink.GenericLink{LinkAttrs: attrs, LinkType: "wireguard"}
	if err := p.LinkAdd(created); err != nil {
		return fmt.Errorf("create link: %w", err)
	}
	p.links = append(p.links, created)
	link, err := p.ownedLink(created)
	if err != nil {
		return err
	}
	if err = p.configure(t.name, cfg); err != nil {
		return errors.New("configure WireGuard failed")
	}
	for _, s := range t.addresses {
		a, _ := netlink.ParseAddr(s)
		a.Flags = unix.IFA_F_NODAD
		if err := p.AddrAdd(link, a); err != nil {
			return fmt.Errorf("address: %w", err)
		}
	}
	if err = p.LinkSetUp(link); err != nil {
		return fmt.Errorf("link up: %w", err)
	}
	for _, s := range t.networks {
		dst := cidr(s)
		if err := p.RouteAdd(&netlink.Route{LinkIndex: link.Attrs().Index, Dst: &dst, Scope: netlink.SCOPE_LINK, Table: table, Priority: 100}); err != nil {
			return fmt.Errorf("tunnel route: %w", err)
		}
	}
	return nil
}

type stats struct {
	ID            string
	Handshake     bool
	Index         int
	HandshakeTime int64
	TX, RX        int64
}

// A lost stop/restart reply can leave either interface present. Only a
// definite kernel not-found result counts as absence, never a query failure.
func (p *probe) link(t tunnel) (netlink.Link, error) {
	link, err := p.LinkByName(t.name)
	var absent netlink.LinkNotFoundError
	if errors.As(err, &absent) {
		return nil, nil
	}
	if err != nil || link == nil || link.Type() != "wireguard" ||
		link.Attrs().Name != t.name || link.Attrs().Index <= 0 {
		return nil, errors.New("cannot verify test interface")
	}
	return link, nil
}

func unreachable(routes []netlink.Route, err error) bool {
	return errors.Is(err, unix.EHOSTUNREACH) || errors.Is(err, unix.ENETUNREACH) ||
		(err == nil && len(routes) == 1 && routes[0].Type == unix.RTN_UNREACHABLE)
}

// RTM_GETROUTE only. For each destination, check the probe's selected link or
// fallback, then ensure neither a neighboring app UID nor shell uses our links.
// Android may have no default network for one or both families.
func (p *probe) lookup(uid uint32, expectedA, expectedB string) error {
	indices := make(map[string]int)
	for _, t := range tunnels {
		link, err := p.link(t)
		required := t.name == expectedA || t.name == expectedB
		if err != nil || (link != nil) != required {
			return fmt.Errorf("unexpected interface state for %s", t.name)
		}
		if link != nil {
			indices[t.name] = link.Attrs().Index
		}
	}
	const shellUID = 2000
	for _, test := range []struct{ target, expected string }{
		{"10.73.1.1", expectedA}, {"fd73:1::1", expectedA},
		{"10.73.2.1", expectedB}, {"fd73:2::1", expectedB},
		{"192.0.2.1", expectedB}, {"2001:db8::1", expectedB},
	} {
		target := net.ParseIP(test.target)
		routes, err := p.RouteGetWithOptions(target, &netlink.RouteGetOptions{UID: &uid})
		if test.expected == "" {
			if !unreachable(routes, err) {
				return fmt.Errorf("%s is not unreachable", test.target)
			}
		} else if err != nil || len(routes) != 1 || routes[0].Type == unix.RTN_UNREACHABLE ||
			routes[0].LinkIndex != indices[test.expected] {
			return fmt.Errorf("route mismatch for %s: expected %s", test.target, test.expected)
		}
		// Flipping the low bit stays within the checked 10000..19999 app range.
		for _, other := range []uint32{uid ^ 1, shellUID} {
			routes, err := p.RouteGetWithOptions(target, &netlink.RouteGetOptions{UID: &other})
			if err != nil && unreachable(routes, err) {
				continue
			}
			if err != nil || len(routes) != 1 || routes[0].Table == table || len(routes[0].MultiPath) != 0 ||
				(routes[0].LinkIndex <= 0 && routes[0].Type != unix.RTN_UNREACHABLE) {
				return fmt.Errorf("cannot confirm UID isolation for %s", test.target)
			}
			for _, index := range indices {
				if routes[0].LinkIndex == index {
					return fmt.Errorf("unrelated UID captured for %s", test.target)
				}
			}
		}
	}
	return nil
}

type deviceLookup func(string) (*wgtypes.Device, error)

// Both stats and stop require the exact keyed kernel device. Names alone can
// be reused after an interface disappears.
func (p *probe) verified(t tunnel, device deviceLookup, cfg wgtypes.Config) (netlink.Link, *wgtypes.Device, error) {
	link, err := p.link(t)
	if err != nil || link == nil {
		return nil, nil, err
	}
	d, err := device(t.name)
	if err != nil || d == nil || d.Name != t.name || d.Type != wgtypes.LinuxKernel || len(d.Peers) != 1 ||
		len(cfg.Peers) != 1 || cfg.PrivateKey == nil ||
		d.Peers[0].PublicKey != cfg.Peers[0].PublicKey || d.PrivateKey != *cfg.PrivateKey {
		return nil, nil, errors.New("not the test interface")
	}
	return link, d, nil
}

func (p *probe) stop(t tunnel, device deviceLookup, cfg wgtypes.Config, cleanup bool) error {
	link, _, err := p.verified(t, device, cfg)
	if err != nil {
		return err
	}
	if link == nil {
		if cleanup {
			return nil
		}
		return errors.New("missing test interface")
	}
	// Delete by the observed index, not by a new lookup of a reusable name.
	return p.LinkDel(link)
}

func (p *probe) counters(uid uint32, phase string, device deviceLookup, ca, cb wgtypes.Config) ([]stats, error) {
	expected := [2]string{tunnels[0].name, tunnels[1].name}
	switch phase {
	case "stats-b":
		expected[0] = ""
	case "stats-a":
		expected[1] = ""
	case "stats":
	default:
		return nil, errors.New("unknown stats phase")
	}
	if err := p.lookup(uid, expected[0], expected[1]); err != nil {
		return nil, err
	}
	configs := [2]wgtypes.Config{ca, cb}
	var result []stats
	for i, t := range tunnels {
		link, d, err := p.verified(t, device, configs[i])
		if err != nil || (link != nil) != (expected[i] != "") {
			return nil, errors.New("unexpected stats interface")
		}
		if link != nil {
			peer := d.Peers[0]
			result = append(result, stats{t.id, !peer.LastHandshakeTime.IsZero(), link.Attrs().Index, peer.LastHandshakeTime.Unix(), peer.TransmitBytes, peer.ReceiveBytes})
		}
	}
	return result, nil
}

// A restart owns only the new A link. Its pre-existing reservations and
// live B belong to the earlier successful init, even if a later lookup fails.
func (p *probe) activate(uid uint32, a, b tunnel, ca, cb wgtypes.Config, init bool) (err error) {
	defer func() {
		if err != nil {
			err = errors.Join(err, p.rollback())
		}
	}()
	if init {
		if err := p.reserve(b, uid, false); err != nil {
			return err
		}
		if err := p.start(b, cb); err != nil {
			return err
		}
		if err := p.lookup(uid, b.name, b.name); err != nil {
			return err
		}
		if err := p.reserve(a, uid, false); err != nil {
			return err
		}
	}
	if err := p.lookup(uid, "", b.name); err != nil {
		return err
	}
	if err := p.start(a, ca); err != nil {
		return err
	}
	return p.lookup(uid, a.name, b.name)
}

// Restart the default without replacing the split link or its reservations.
func (p *probe) restartDefault(uid uint32, a, b tunnel, cb wgtypes.Config) error {
	if err := p.lookup(uid, a.name, ""); err != nil {
		return err
	}
	if err := p.start(b, cb); err != nil {
		return errors.Join(err, p.rollback())
	}
	if err := p.lookup(uid, a.name, b.name); err != nil {
		return errors.Join(err, p.rollback())
	}
	return nil
}

func run() error {
	uid, err := guestUID()
	if err != nil {
		return err
	}
	usersMode := len(os.Args) == 3
	var other uint32
	if usersMode {
		if other, err = secondaryUID(os.Args[1], os.Args[2], uid); err != nil {
			return err
		}
	} else if len(os.Args) != 2 {
		return errors.New("missing phase")
	}
	client, err := wgctrl.New()
	if err != nil {
		return errors.New("cannot open WireGuard control")
	}
	defer client.Close()

	data, err := io.ReadAll(io.LimitReader(os.Stdin, 4098))
	if err != nil || len(data) > 4097 {
		return errors.New("invalid input")
	}
	defer clear(data)
	pair := bytes.Split(data, []byte{0})
	if len(pair) != 2 {
		return errors.New("expected two fixtures")
	}
	a, b := tunnels[0], tunnels[1]
	ca, err := a.config(pair[0])
	if err != nil {
		return err
	}
	cb, err := b.config(pair[1])
	if err != nil {
		return err
	}
	if *ca.PrivateKey == *cb.PrivateKey || ca.Peers[0].PublicKey == cb.Peers[0].PublicKey {
		return errors.New("expected independent keys")
	}
	if usersMode {
		return newUsersProbe(new(netlink.Handle), client.ConfigureDevice, client.Device,
			uid, other, ca, cb).run(os.Args[1], os.Stdout)
	}
	// B is a default for the probe UID only. The host peers, kernel transport
	// sockets and all other apps stay outside these rules.
	b.networks = []string{"0.0.0.0/0", "::/0"}
	cb.Peers[0].AllowedIPs = []net.IPNet{cidr(b.networks[0]), cidr(b.networks[1])}

	probe := probe{kernel: new(netlink.Handle), configure: client.ConfigureDevice}
	switch os.Args[1] {
	case "init":
		if err := probe.activate(uid, a, b, ca, cb, true); err != nil {
			return err
		}
		fmt.Printf("ready uid=%d\n", uid)
	case "stop-a":
		if err := probe.stop(a, client.Device, ca, false); err != nil {
			return err
		}
		return probe.lookup(uid, "", b.name)
	case "start-a":
		return probe.activate(uid, a, b, ca, cb, false)
	case "stop-b":
		if err := probe.stop(b, client.Device, cb, false); err != nil {
			return err
		}
		return probe.lookup(uid, a.name, "")
	case "start-b":
		return probe.restartDefault(uid, a, b, cb)
	case "cleanup":
		// Keep every fallback in place until both links are confirmed down.
		if err := errors.Join(probe.stop(a, client.Device, ca, true), probe.stop(b, client.Device, cb, true)); err != nil {
			return err
		}
		return errors.Join(probe.reserve(a, uid, true), probe.reserve(b, uid, true))
	case "stats", "stats-a", "stats-b":
		result, err := probe.counters(uid, os.Args[1], client.Device, ca, cb)
		if err != nil {
			return err
		}
		return json.NewEncoder(os.Stdout).Encode(result)
	default:
		return errors.New("unknown phase")
	}
	return nil
}

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
