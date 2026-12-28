package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"reflect"
	"strconv"

	"github.com/vishvananda/netlink"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

// This experiment is separate from the owner's split/default setup in main.go.
// Both split links stay up while each installed app UID may use only one.
const (
	ownerTable = 57732
	otherTable = 57733
)

// An assignment gives the tunnel index allowed for the owner and other UID.
type assignment [2]int

var (
	denied  = assignment{-1, -1}
	initial = assignment{0, 1}
	swapped = assignment{1, 0}
)

var peerAddresses = [2][2]string{
	{"10.73.1.1", "fd73:1::1"},
	{"10.73.2.1", "fd73:2::1"},
}

func usersNumber(phase, value string) (uint32, error) {
	switch phase {
	case "users-init", "users-stats", "users-revoke", "users-denied", "users-grant", "users-swapped", "users-cleanup":
	default:
		return 0, errors.New("unknown users phase")
	}
	n, err := strconv.ParseUint(value, 10, 32)
	if err != nil || n < 10 || n > 99 || strconv.FormatUint(n, 10) != value {
		return 0, errors.New("unexpected temporary user")
	}
	return uint32(n), nil
}

func secondaryUID(phase, value string, owner uint32) (uint32, error) {
	user, err := usersNumber(phase, value)
	if err != nil {
		return 0, err
	}
	uid, err := installedUID(user)
	if err != nil {
		return 0, err
	}
	if uid != user*uidsPerUser+owner {
		return 0, errors.New("probe UID does not match across users")
	}
	return uid, nil
}

type usersKernel interface {
	kernel
	RuleList(int) ([]netlink.Rule, error)
	RouteListFiltered(int, *netlink.Route, uint64) ([]netlink.Route, error)
}

type usersProbe struct {
	probe
	inventory usersKernel
	device    deviceLookup
	uids      [2]uint32
	configs   [2]wgtypes.Config
	guards    []reservation    // the complete expected set, not a journal
	granted   []*netlink.Route // peer routes acknowledged by this invocation
}

type linkPair [2]netlink.Link

func newUsersProbe(k usersKernel, configure func(string, wgtypes.Config) error, device deviceLookup,
	owner, other uint32, ca, cb wgtypes.Config) *usersProbe {
	u := &usersProbe{probe: probe{kernel: k, configure: configure}, inventory: k, device: device,
		uids: [2]uint32{owner, other}, configs: [2]wgtypes.Config{ca, cb}}
	for i, uid := range u.uids {
		for _, t := range tunnels {
			for _, network := range t.networks {
				u.guards = append(u.guards, guard(network, uid, ownerTable+i))
			}
		}
	}
	return u
}

func (u *usersProbe) run(phase string, out io.Writer) error {
	switch phase {
	case "users-init":
		if err := u.setup(); err != nil {
			return err
		}
		_, err := fmt.Fprintf(out, "ready owner=%d other=%d\n", u.uids[0], u.uids[1])
		return err
	case "users-revoke":
		return u.revokeInitial()
	case "users-grant":
		return u.grantSwapped()
	case "users-cleanup":
		return u.cleanup()
	case "users-stats", "users-denied", "users-swapped":
		want := initial
		switch phase {
		case "users-denied":
			want = denied
		case "users-swapped":
			want = swapped
		}
		result, err := u.userCounters(want)
		if err != nil {
			return err
		}
		if phase == "users-denied" {
			// Without a session, silence from a peer would not show a denial.
			for _, s := range result {
				if !s.Handshake {
					return errors.New("denied tunnel is not authenticated")
				}
			}
		}
		return json.NewEncoder(out).Encode(result)
	}
	return errors.New("unknown users phase")
}

func peerRoutes(user, tunnel int, link netlink.Link) []*netlink.Route {
	var routes []*netlink.Route
	for _, network := range tunnels[tunnel].networks {
		dst := cidr(network)
		family := unix.AF_INET
		if dst.IP.To4() == nil {
			family = unix.AF_INET6
		}
		routes = append(routes, &netlink.Route{LinkIndex: link.Attrs().Index, Dst: &dst, Family: family,
			Scope: netlink.SCOPE_LINK, Table: ownerTable + user, Priority: 100, Type: unix.RTN_UNICAST})
	}
	return routes
}

func sameRule(got netlink.Rule, want *netlink.Rule) bool {
	if got.Dst == nil || got.UIDRange == nil || got.Dst.String() != want.Dst.String() || *got.UIDRange != *want.UIDRange {
		return false
	}
	// A dump may use a different IP byte length. Compare all fields decoded by
	// netlink v1.3.1. Its rule dump omits the action and unknown attributes.
	got.Dst, got.UIDRange = want.Dst, want.UIDRange
	return reflect.DeepEqual(got, *want)
}

func sameRoute(got netlink.Route, want *netlink.Route) bool {
	// Linux reports loopback as the device of an IPv6 unreachable route.
	index := got.LinkIndex == want.LinkIndex ||
		want.Type == unix.RTN_UNREACHABLE && want.Family == unix.AF_INET6 && got.LinkIndex == 1
	return index && got.Dst != nil && got.Dst.String() == want.Dst.String() &&
		got.Family == want.Family && got.Table == want.Table && got.Priority == want.Priority && got.Type == want.Type &&
		got.Gw == nil && got.Via == nil && got.Src == nil && got.Encap == nil && got.Tos == 0 && len(got.MultiPath) == 0
}

// A concurrent netd update can interrupt a dump. Never use a partial result.
func dump[T any](list func() ([]T, error)) ([]T, error) {
	for attempt := 0; ; attempt++ {
		result, err := list()
		if err == nil {
			return result, nil
		}
		if attempt == 2 || !errors.Is(err, netlink.ErrDumpInterrupted) {
			return nil, errors.New("cannot list routing policy")
		}
	}
}

type policy struct {
	blocks, rules []bool    // indexed like usersProbe.guards
	peers         [2][2]int // number of address families, by user then tunnel
}

func (p policy) empty() bool {
	for i := range p.rules {
		if p.rules[i] || p.blocks[i] {
			return false
		}
	}
	return p.peers == [2][2]int{}
}

func (p policy) matches(want assignment) bool {
	for i := range p.rules {
		if !p.rules[i] || !p.blocks[i] {
			return false
		}
	}
	for user, peers := range p.peers {
		for tunnel, count := range peers {
			if want[user] == tunnel && count != 2 || want[user] != tunnel && count != 0 {
				return false
			}
		}
	}
	return true
}

// Read all rules that could select a test table, and every route in those
// tables. Anything not created by this experiment is a conflict.
func (u *usersProbe) snapshot(links linkPair) (policy, error) {
	state := policy{blocks: make([]bool, len(u.guards)), rules: make([]bool, len(u.guards))}
	var zero policy
	type peer struct {
		route        *netlink.Route
		user, tunnel int
		seen         bool
	}
	var peers []peer
	for user := range u.uids {
		for tunnel, link := range links {
			if link == nil {
				continue
			}
			for _, r := range peerRoutes(user, tunnel, link) {
				peers = append(peers, peer{route: r, user: user, tunnel: tunnel})
			}
		}
	}
	for _, family := range []int{unix.AF_INET, unix.AF_INET6} {
		rules, err := dump(func() ([]netlink.Rule, error) { return u.inventory.RuleList(family) })
		if err != nil {
			return zero, err
		}
	nextRule:
		for _, got := range rules {
			if got.Priority != priority && got.Table != table && got.Table != ownerTable && got.Table != otherTable {
				continue
			}
			for i, g := range u.guards {
				if !state.rules[i] && sameRule(got, g.rule) {
					state.rules[i] = true
					continue nextRule
				}
			}
			return zero, errors.New("conflicting test rule")
		}
		for _, id := range []int{table, ownerTable, otherTable} {
			routes, err := dump(func() ([]netlink.Route, error) {
				return u.inventory.RouteListFiltered(family, &netlink.Route{Table: id}, netlink.RT_FILTER_TABLE)
			})
			if err != nil {
				return zero, err
			}
		nextRoute:
			for _, got := range routes {
				for i, g := range u.guards {
					if !state.blocks[i] && sameRoute(got, g.block) {
						state.blocks[i] = true
						continue nextRoute
					}
				}
				for i := range peers {
					if !peers[i].seen && sameRoute(got, peers[i].route) {
						peers[i].seen = true
						state.peers[peers[i].user][peers[i].tunnel]++
						continue nextRoute
					}
				}
				return zero, errors.New("conflicting test route")
			}
		}
	}
	return state, nil
}

// Identify any present links by name, type, both keys and split AllowedIPs.
func (u *usersProbe) identified() (linkPair, [2]*wgtypes.Device, error) {
	var links linkPair
	var devices [2]*wgtypes.Device
	for i, t := range tunnels {
		link, device, err := u.verified(t, u.device, u.configs[i])
		if err != nil {
			return linkPair{}, [2]*wgtypes.Device{}, err
		}
		if link == nil {
			continue
		}
		allowed := make(map[string]bool)
		for _, network := range device.Peers[0].AllowedIPs {
			allowed[network.String()] = true
		}
		if len(device.Peers[0].AllowedIPs) != 2 || !allowed[t.networks[0]] || !allowed[t.networks[1]] {
			return linkPair{}, [2]*wgtypes.Device{}, errors.New("unexpected tunnel networks")
		}
		links[i], devices[i] = link, device
	}
	return links, devices, nil
}

func (u *usersProbe) live() (linkPair, [2]*wgtypes.Device, error) {
	links, devices, err := u.identified()
	if err == nil && (links[0] == nil || links[1] == nil) {
		err = errors.New("missing test interface")
	}
	return links, devices, err
}

func (u *usersProbe) absent() error {
	for _, t := range tunnels {
		link, err := u.link(t)
		if err != nil {
			return err
		}
		if link != nil {
			return errors.New("test interface is present")
		}
	}
	return nil
}

func (u *usersProbe) verify(want assignment, links linkPair) error {
	state, err := u.snapshot(links)
	if err != nil {
		return err
	}
	if !state.matches(want) {
		return errors.New("unexpected user routing policy")
	}
	for user, uid := range u.uids {
		for tunnel, addresses := range peerAddresses {
			for _, address := range addresses {
				routes, err := u.RouteGetWithOptions(net.ParseIP(address), &netlink.RouteGetOptions{UID: &uid})
				if want[user] != tunnel {
					if !unreachable(routes, err) {
						return fmt.Errorf("UID %d can route to %s", uid, address)
					}
				} else if err != nil || len(routes) != 1 || routes[0].Type != unix.RTN_UNICAST ||
					len(routes[0].MultiPath) != 0 || routes[0].LinkIndex != links[tunnel].Attrs().Index {
					return fmt.Errorf("UID %d route mismatch for %s", uid, address)
				}
			}
		}
	}
	return u.unrelated(links)
}

// Check a neighboring app and shell in each user, plus the same app ID in a
// third user. None may select a test link or table.
func (u *usersProbe) unrelated(links linkPair) error {
	const shellUID = 2000
	owner, other := u.uids[0], u.uids[1]
	for _, uid := range []uint32{owner ^ 1, other ^ 1, shellUID, other - owner + shellUID, other + uidsPerUser} {
		for _, addresses := range peerAddresses {
			for _, address := range addresses {
				routes, err := u.RouteGetWithOptions(net.ParseIP(address), &netlink.RouteGetOptions{UID: &uid})
				if err != nil && unreachable(routes, err) {
					// The rule dump already proves this UID cannot match a guard.
					continue
				}
				if err != nil || len(routes) != 1 || len(routes[0].MultiPath) != 0 ||
					routes[0].Table == table || routes[0].Table == ownerTable || routes[0].Table == otherTable ||
					(routes[0].LinkIndex <= 0 && routes[0].Type != unix.RTN_UNREACHABLE) {
					return fmt.Errorf("cannot confirm isolation of UID %d", uid)
				}
				for _, link := range links {
					if link != nil && link.Attrs().Index == routes[0].LinkIndex {
						return fmt.Errorf("unrelated UID %d captured", uid)
					}
				}
			}
		}
	}
	return nil
}

func (u *usersProbe) grant(want assignment, links linkPair) error {
	for user, tunnel := range want {
		for _, r := range peerRoutes(user, tunnel, links[tunnel]) {
			if err := u.RouteAdd(r); err != nil {
				return fmt.Errorf("grant peer route: %w", err)
			}
			u.granted = append(u.granted, r)
		}
	}
	return nil
}

// Try every route even after an error so one failure does not leave the rest.
func (u *usersProbe) revoke(routes []*netlink.Route) error {
	var result error
	for _, r := range routes {
		if err := u.RouteDel(r); err != nil {
			result = errors.Join(result, fmt.Errorf("revoke peer route: %w", err))
		}
	}
	return result
}

func (u *usersProbe) setup() (err error) {
	if err := u.absent(); err != nil {
		return err
	}
	state, err := u.snapshot(linkPair{})
	if err != nil {
		return err
	}
	if !state.empty() {
		return errors.New("test routing policy already exists")
	}
	defer func() {
		if err != nil {
			err = errors.Join(err, u.undoSetup())
		}
	}()
	for _, g := range u.guards {
		if err := u.RouteAdd(g.block); err != nil {
			return fmt.Errorf("reserve route: %w", err)
		}
		u.reservations = append(u.reservations, reservation{block: g.block})
		if err := u.RuleAdd(g.rule); err != nil {
			return fmt.Errorf("reserve rule: %w", err)
		}
		u.reservations[len(u.reservations)-1].rule = g.rule
	}
	if err := u.verify(denied, linkPair{}); err != nil {
		return err
	}
	for i, t := range tunnels {
		t.networks = nil // start must not add routes to the owner experiment's table
		if err := u.start(t, u.configs[i]); err != nil {
			return err
		}
	}
	links, _, err := u.live()
	if err != nil {
		return err
	}
	for i, link := range links {
		if link.Attrs().Index != u.links[i].Attrs().Index {
			return errors.New("interface index changed")
		}
	}
	if err := u.verify(denied, links); err != nil {
		return err
	}
	if err := u.grant(initial, links); err != nil {
		return err
	}
	return u.verify(initial, links)
}

// Undo only this invocation's additions. If either link might survive, retain
// every guard so no destination falls through to the ordinary network.
func (u *usersProbe) undoSetup() error {
	revoked := u.revoke(u.granted)
	var result error
	for _, created := range u.links {
		link, err := u.ownedLink(created)
		if err != nil || u.LinkDel(link) != nil {
			result = errors.Join(result, errors.New("rollback link failed"))
		}
	}
	if result == nil {
		for _, created := range u.links {
			link, err := u.link(tunnel{name: created.Attrs().Name})
			if err != nil || link != nil {
				result = errors.Join(result, errors.New("cannot confirm link removal"))
			}
		}
	}
	if result != nil {
		return errors.Join(revoked, result, errors.New("routing guards retained"))
	}
	// Deleting a link also deletes any route that could not be revoked.
	for _, r := range u.reservations {
		result = errors.Join(result, u.release(r))
	}
	return result
}

// Remove the initial grants and leave both UIDs denied with both links up.
func (u *usersProbe) revokeInitial() (err error) {
	links, _, err := u.live()
	if err != nil {
		return err
	}
	if err := u.verify(initial, links); err != nil {
		return err
	}
	// Once revocation starts, an error leaves both UIDs denied. Never restore
	// the old assignment from an uncertain state.
	defer func() {
		if err != nil {
			err = errors.Join(err, u.closeAccess(links))
		}
	}()
	var old []*netlink.Route
	for user, tunnel := range initial {
		old = append(old, peerRoutes(user, tunnel, links[tunnel])...)
	}
	if err := u.revoke(old); err != nil {
		return err
	}
	return u.verify(denied, links)
}

// Add the swapped grants. This runs in a later process than revokeInitial, so
// it must confirm the denied state itself before the first addition.
func (u *usersProbe) grantSwapped() (err error) {
	links, _, err := u.live()
	if err != nil {
		return err
	}
	if err := u.verify(denied, links); err != nil {
		return err
	}
	// An error after the first addition returns both UIDs to denied.
	defer func() {
		if err != nil {
			err = errors.Join(err, u.closeAccess(links))
		}
	}()
	if err := u.grant(swapped, links); err != nil {
		return err
	}
	return u.verify(swapped, links)
}

// If routes cannot be confirmed revoked, remove the verified links instead.
// Guards stay in either case until users-cleanup.
func (u *usersProbe) closeAccess(links linkPair) error {
	revoked := u.revoke(u.granted)
	if revoked == nil && u.verify(denied, links) == nil {
		return nil
	}
	return errors.Join(revoked, u.removeLinks())
}

func (u *usersProbe) removeLinks() error {
	links, _, err := u.identified()
	if err != nil {
		return err
	}
	var result error
	for _, link := range links {
		if link != nil && u.LinkDel(link) != nil {
			result = errors.Join(result, errors.New("remove test link failed"))
		}
	}
	if result != nil {
		return result
	}
	return u.absent()
}

func (u *usersProbe) userCounters(want assignment) ([]stats, error) {
	links, devices, err := u.live()
	if err != nil {
		return nil, err
	}
	if err := u.verify(want, links); err != nil {
		return nil, err
	}
	var result []stats
	for i, t := range tunnels {
		peer := devices[i].Peers[0]
		result = append(result, stats{t.id, !peer.LastHandshakeTime.IsZero(), links[i].Attrs().Index,
			peer.LastHandshakeTime.Unix(), peer.TransmitBytes, peer.ReceiveBytes})
	}
	return result, nil
}

// Accept a partial setup, but verify every resource before deleting the first.
func (u *usersProbe) cleanup() error {
	links, _, err := u.identified()
	if err != nil {
		return err
	}
	if _, err := u.snapshot(links); err != nil {
		return err
	}
	if err := u.removeLinks(); err != nil {
		return err
	}
	// With both links absent, any remaining peer route is a conflict.
	state, err := u.snapshot(linkPair{})
	if err != nil {
		return err
	}
	var result error
	for i, g := range u.guards {
		switch {
		case state.blocks[i]:
			if !state.rules[i] {
				g.rule = nil
			}
			result = errors.Join(result, u.release(g))
		case state.rules[i]:
			if u.RuleDel(g.rule) != nil {
				result = errors.Join(result, errors.New("release rule failed"))
			}
		}
	}
	if result != nil {
		return result
	}
	state, err = u.snapshot(linkPair{})
	if err != nil {
		return err
	}
	if !state.empty() {
		return errors.New("test routing policy remains")
	}
	return nil
}
