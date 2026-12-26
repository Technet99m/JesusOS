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
	out, err := exec.Command("/system/bin/pm", "list", "packages", "-U", "--user", "0", app).Output()
	prefix := "package:" + app + " uid:"
	if err != nil || !strings.HasPrefix(string(out), prefix) {
		return 0, errors.New("missing probe")
	}
	u, err := strconv.ParseUint(strings.TrimSpace(string(out)[len(prefix):]), 10, 32)
	if err != nil || u < 10000 || u > 19999 {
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
	links  []netlink.Link
	rules  []*netlink.Rule
	blocks []*netlink.Route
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
	for _, rule := range p.rules {
		if p.RuleDel(rule) != nil {
			result = errors.Join(result, errors.New("rollback rule failed"))
		}
	}
	for _, block := range p.blocks {
		if p.RouteDel(block) != nil {
			result = errors.Join(result, errors.New("rollback block failed"))
		}
	}
	return result
}

// Install an unreachable fallback before attaching the app's per-prefix rules.
// Neither a lost handshake nor removing an interface may send traffic to the LAN.
func (p *probe) reserve(t tunnel, uid uint32, remove bool) error {
	for _, network := range t.networks {
		dst := cidr(network)
		family := unix.AF_INET
		if dst.IP.To4() == nil {
			family = unix.AF_INET6
		}
		block := &netlink.Route{Dst: &dst, Table: table, Family: family,
			Priority: 32000, Type: unix.RTN_UNREACHABLE}
		r := netlink.NewRule()
		r.Family = family
		r.UIDRange = netlink.NewRuleUIDRange(uid, uid)
		r.Dst = &dst
		r.Table = table
		r.Priority = priority
		if remove {
			if err := p.RuleDel(r); err != nil {
				return errors.New("release rule failed")
			}
			if err := p.RouteDel(block); err != nil {
				return errors.New("release block failed")
			}
			continue
		}
		if err := p.RouteAdd(block); err != nil {
			return fmt.Errorf("reserve route: %w", err)
		}
		p.blocks = append(p.blocks, block)
		if err := p.RuleAdd(r); err != nil {
			return fmt.Errorf("reserve rule: %w", err)
		}
		p.rules = append(p.rules, r)
	}
	return nil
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

// Check the kernel's route lookup for the normal app UID without sending packets.
// Before reserving A, B's default must win. Removing A must leave an unreachable
// route for each of its two prefixes, even with B's default still installed.
// The two documentation addresses exercise B outside both peer subnets,
// including while A's interface is absent. No packets go to those addresses.
func (p *probe) lookup(uid uint32, expectedA, expectedB string) error {
	for _, test := range []struct{ target, expected string }{
		{"10.73.1.1", expectedA}, {"fd73:1::1", expectedA},
		{"10.73.2.1", expectedB}, {"fd73:2::1", expectedB},
		{"192.0.2.1", expectedB}, {"2001:db8::1", expectedB},
	} {
		target, expected := test.target, test.expected
		routes, err := p.RouteGetWithOptions(net.ParseIP(target), &netlink.RouteGetOptions{UID: &uid})
		if expected == "" {
			if errors.Is(err, unix.EHOSTUNREACH) || errors.Is(err, unix.ENETUNREACH) {
				continue
			}
			if err == nil && len(routes) == 1 && routes[0].Type == unix.RTN_UNREACHABLE {
				continue
			}
			return fmt.Errorf("%s is not unreachable", target)
		}
		link, e := p.LinkByName(expected)
		if e != nil || err != nil || len(routes) != 1 || routes[0].LinkIndex != link.Attrs().Index {
			return fmt.Errorf("route mismatch for %s: expected %s", target, expected)
		}
	}
	return nil
}

func (t tunnel) stop(client *wgctrl.Client, cfg wgtypes.Config) error {
	d, err := client.Device(t.name)
	if err != nil || d.Type != wgtypes.LinuxKernel || len(d.Peers) != 1 ||
		d.Peers[0].PublicKey != cfg.Peers[0].PublicKey || d.PrivateKey != *cfg.PrivateKey {
		return errors.New("not the test interface")
	}
	link, err := netlink.LinkByName(t.name)
	if err != nil {
		return errors.New("missing interface")
	}
	return netlink.LinkDel(link)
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
	if len(os.Args) != 2 {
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
		if err := a.stop(client, ca); err != nil {
			return err
		}
		return probe.lookup(uid, "", b.name)
	case "start-a":
		return probe.activate(uid, a, b, ca, cb, false)
	case "stop-b":
		if err := b.stop(client, cb); err != nil {
			return err
		}
		return probe.lookup(uid, a.name, "")
	case "start-b":
		return probe.restartDefault(uid, a, b, cb)
	case "cleanup-a":
		if err := probe.lookup(uid, a.name, ""); err != nil {
			return err
		}
		if err := a.stop(client, ca); err != nil {
			return err
		}
		return errors.Join(probe.reserve(a, uid, true), probe.reserve(b, uid, true))
	case "cleanup-b":
		// A was removed deliberately. Retain its reservation until B is down.
		if err := probe.lookup(uid, "", b.name); err != nil {
			return err
		}
		if err := b.stop(client, cb); err != nil {
			return err
		}
		return errors.Join(probe.reserve(a, uid, true), probe.reserve(b, uid, true))
	case "cleanup":
		// Stop sending all test traffic before releasing the fail-closed paths.
		if err := errors.Join(a.stop(client, ca), b.stop(client, cb)); err != nil {
			return err
		}
		return errors.Join(probe.reserve(a, uid, true), probe.reserve(b, uid, true))
	case "stats", "stats-a", "stats-b":
		expectedA, expectedB := a.name, b.name
		if os.Args[1] == "stats-b" {
			expectedA = ""
		} else if os.Args[1] == "stats-a" {
			expectedB = ""
		}
		if err := probe.lookup(uid, expectedA, expectedB); err != nil {
			return err
		}
		var result []stats
		for _, t := range tunnels {
			if os.Args[1] != "stats" && os.Args[1] != "stats-"+t.id {
				if _, err := netlink.LinkByName(t.name); err == nil {
					return errors.New("stopped interface still present")
				}
				continue
			}
			d, err := client.Device(t.name)
			if err != nil || d.Type != wgtypes.LinuxKernel || len(d.Peers) != 1 {
				return errors.New("expected one peer per kernel interface")
			}
			p := d.Peers[0]
			link, err := netlink.LinkByName(t.name)
			if err != nil {
				return errors.New("cannot get interface index")
			}
			result = append(result, stats{t.id, !p.LastHandshakeTime.IsZero(), link.Attrs().Index, p.LastHandshakeTime.Unix(), p.TransmitBytes, p.ReceiveBytes})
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
