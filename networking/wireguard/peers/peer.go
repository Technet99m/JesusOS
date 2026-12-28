package main

import (
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
	"golang.zx2c4.com/wireguard/tun/netstack"
	"golang.zx2c4.com/wireguard/wgctrl/wgtypes"
)

const mtu = 1280

type network struct {
	name           string
	server, client [2]netip.Addr
	routes         [2]netip.Prefix
}

func plan(shared bool) [2]network {
	all := networks(shared, 2)
	return [2]network{all[0], all[1]}
}

func networks(shared bool, count int) []network {
	result := make([]network, count)
	for i := range result {
		name := string(rune('a' + i))
		v4 := fmt.Sprintf("10.73.%d.", i+1)
		v6 := fmt.Sprintf("fd73:%d::", i+1)
		n := network{
			name:   name,
			server: [2]netip.Addr{netip.MustParseAddr(v4 + "1"), netip.MustParseAddr(v6 + "1")},
			client: [2]netip.Addr{netip.MustParseAddr(v4 + "2"), netip.MustParseAddr(v6 + "2")},
			routes: [2]netip.Prefix{netip.MustParsePrefix(v4 + "0/24"), netip.MustParsePrefix(v6 + "/64")},
		}
		if shared {
			n.client = [2]netip.Addr{netip.MustParseAddr("10.73.0.2"), netip.MustParseAddr("fd73::2")}
		}
		result[i] = n
	}
	return result
}

func (n network) clientRoutes() [2]netip.Prefix {
	return [2]netip.Prefix{netip.PrefixFrom(n.client[0], 32), netip.PrefixFrom(n.client[1], 128)}
}

func (n network) config(clientKey, serverPublic wgtypes.Key, port uint16) []byte {
	addresses := n.clientRoutes()
	return fmt.Appendf(nil, `[Interface]
PrivateKey = %s
Address = %s, %s
MTU = %d

[Peer]
PublicKey = %s
AllowedIPs = %s, %s
Endpoint = 10.0.2.2:%d
PersistentKeepalive = 5
`, clientKey.String(), addresses[0], addresses[1], mtu, serverPublic.String(), n.routes[0], n.routes[1], port)
}

// Count decrypted probes for other fixtures before the peer stack can discard them.
type observedTun struct {
	tun.Device
	local [2]netip.Addr
	wrong atomic.Uint64
}

func (t *observedTun) Write(bufs [][]byte, offset int) (int, error) {
	for _, b := range bufs {
		p := b[offset:]
		var dst netip.Addr
		if len(p) >= 20 && p[0]>>4 == 4 {
			dst = netip.AddrFrom4([4]byte(p[16:20]))
		}
		if len(p) >= 40 && p[0]>>4 == 6 {
			dst = netip.AddrFrom16([16]byte(p[24:40]))
		}
		if dst == t.local[0] || dst == t.local[1] {
			continue
		}
		for _, n := range probeNetworks {
			if dst == n.server[0] || dst == n.server[1] {
				t.wrong.Add(1)
			}
		}
	}
	return t.Device.Write(bufs, offset)
}

var probeNetworks = networks(false, 4)

type tunnel struct {
	observed *observedTun
	dev      *device.Device
	stack    *netstack.Net
	bind     *loopbackBind
}

func newTunnel(local [2]netip.Addr, private, remote wgtypes.Key, allowed [2]netip.Prefix, port uint16) (*tunnel, error) {
	tun, stack, err := netstack.CreateNetTUN(local[:], nil, mtu)
	if err != nil {
		return nil, err
	}
	bind := new(loopbackBind)
	observed := &observedTun{Device: tun, local: local}
	dev := device.NewDevice(observed, bind, device.NewLogger(device.LogLevelSilent, ""))
	conf := fmt.Sprintf("private_key=%s\npublic_key=%s\nallowed_ip=%s\nallowed_ip=%s\n",
		hex.EncodeToString(private[:]), hex.EncodeToString(remote[:]), allowed[0], allowed[1])
	if port != 0 {
		conf += fmt.Sprintf("endpoint=127.0.0.1:%d\n", port)
	}
	// UAPI errors can echo the input. Never forward raw errors or the config.
	if dev.IpcSet(conf) != nil {
		dev.Close()
		return nil, errors.New("WireGuard rejected the local fixture configuration")
	}
	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, err
	}
	return &tunnel{observed, dev, stack, bind}, nil
}

type peer struct {
	*tunnel
	web       *http.Server
	state     string
	requests  [2]atomic.Uint64
	resolvers []net.PacketConn
	answers   [2]atomic.Uint64
	failed    atomic.Bool
}

func startPeer(n network) (*peer, []byte, error) {
	key, err := wgtypes.GeneratePrivateKey()
	if err != nil {
		return nil, nil, err
	}
	client, err := wgtypes.GeneratePrivateKey()
	if err != nil {
		return nil, nil, err
	}
	t, err := newTunnel(n.server, key, client.PublicKey(), n.clientRoutes(), 0)
	if err != nil {
		return nil, nil, err
	}
	p := &peer{tunnel: t, state: "up"}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		remote, err := netip.ParseAddrPort(r.RemoteAddr)
		if err != nil {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		if remote.Addr().Is4() {
			p.requests[0].Add(1)
		} else {
			p.requests[1].Add(1)
		}
		w.Header().Set("Cache-Control", "no-store")
		fmt.Fprintf(w, "peer-%s\n", n.name)
	})
	p.web = &http.Server{Handler: mux, ReadTimeout: 5 * time.Second, WriteTimeout: 5 * time.Second,
		IdleTimeout: 5 * time.Second, MaxHeaderBytes: 4096, ErrorLog: log.New(io.Discard, "", 0)}
	for i, addr := range n.server {
		dns, err := t.stack.ListenUDPAddrPort(netip.AddrPortFrom(addr, 53))
		if err != nil {
			p.close()
			return nil, nil, err
		}
		p.resolvers = append(p.resolvers, dns)
		go serveDNS(dns, addr, &p.answers[i])
		listener, err := t.stack.ListenTCPAddrPort(netip.AddrPortFrom(addr, 8080))
		if err != nil {
			p.close()
			return nil, nil, err
		}
		go func() {
			if err := p.web.Serve(listener); !errors.Is(err, http.ErrServerClosed) {
				p.failed.Store(true)
			}
		}()
	}
	stats, err := p.stats()
	if err != nil || stats.Port == 0 {
		p.close()
		return nil, nil, errors.New("peer port unavailable")
	}
	return p, n.config(client, key.PublicKey(), stats.Port), nil
}

func (p *peer) close() {
	for _, dns := range p.resolvers {
		dns.Close()
	}
	p.web.Close()
	p.dev.Close()
}

func (p *peer) change(action string) error {
	switch action {
	case "down":
		if err := p.dev.Down(); err != nil {
			return err
		}
		p.state = "down"
	case "up":
		if err := p.dev.Up(); err != nil {
			return err
		}
		p.bind.drop.Store(false)
		p.state = "up"
	case "drop":
		if p.state != "down" {
			p.bind.drop.Store(true)
			p.state = "dropped"
		}
	default:
		return errors.New("unknown peer control")
	}
	return nil
}

type stats struct {
	Wrong     uint64 `json:"wrong_destination"`
	State     string `json:"state"`
	Port      uint16 `json:"listen_port"`
	Handshake int64  `json:"last_handshake_unix"`
	RX        uint64 `json:"rx_bytes"`
	TX        uint64 `json:"tx_bytes"`
	DNS4      uint64 `json:"dns_v4"`
	DNS6      uint64 `json:"dns_v6"`
	V4        uint64 `json:"requests_v4"`
	V6        uint64 `json:"requests_v6"`
	Dropped   uint64 `json:"dropped_datagrams"`
}

func (p *peer) stats() (stats, error) {
	if p.failed.Load() {
		return stats{}, errors.New("health listener stopped unexpectedly")
	}
	raw, err := p.dev.IpcGet()
	if err != nil {
		return stats{}, errors.New("WireGuard counters unavailable")
	}
	// UAPI returns private material alongside counters. Only allow numeric fields.
	s := stats{Wrong: p.observed.wrong.Load(),
		State: p.state, Dropped: p.bind.dropped.Load(),
		DNS4: p.answers[0].Load(), DNS6: p.answers[1].Load(),
		V4: p.requests[0].Load(), V6: p.requests[1].Load(),
	}
	for _, line := range strings.Split(raw, "\n") {
		k, v, _ := strings.Cut(line, "=")
		switch k {
		case "listen_port":
			var port uint64
			port, err = strconv.ParseUint(v, 10, 16)
			s.Port = uint16(port)
		case "last_handshake_time_sec":
			s.Handshake, err = strconv.ParseInt(v, 10, 64)
		case "rx_bytes":
			s.RX, err = strconv.ParseUint(v, 10, 64)
		case "tx_bytes":
			s.TX, err = strconv.ParseUint(v, 10, 64)
		}
		if err != nil {
			return stats{}, errors.New("invalid WireGuard counter")
		}
	}
	return s, nil
}
