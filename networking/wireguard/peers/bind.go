package main

import (
	"errors"
	"net"
	"net/netip"
	"sync/atomic"

	"golang.zx2c4.com/wireguard/conn"
)

// wireguard-go's standard UDP bind listens on every interface. This fixture
// uses only the emulator's host-loopback alias, even for dual-stack tunnels.
var localhost = netip.MustParseAddr("127.0.0.1")

type loopbackBind struct {
	socket  atomic.Pointer[net.UDPConn]
	drop    atomic.Bool
	dropped atomic.Uint64 // Raw inbound datagrams discarded by drop, across reopens.
}

func (b *loopbackBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	addr := netip.AddrPortFrom(localhost, port)
	socket, err := net.ListenUDP("udp4", net.UDPAddrFromAddrPort(addr))
	if err != nil {
		return nil, 0, err
	}
	if !b.socket.CompareAndSwap(nil, socket) {
		socket.Close()
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	receive := func(bufs [][]byte, sizes []int, endpoints []conn.Endpoint) (int, error) {
		for {
			n, from, err := socket.ReadFromUDPAddrPort(bufs[0])
			if err != nil {
				return 0, err
			}
			if from.Addr() != localhost {
				continue
			}
			if b.drop.Load() {
				b.dropped.Add(1)
				continue
			}
			sizes[0] = n
			endpoints[0] = &conn.StdNetEndpoint{AddrPort: from}
			return 1, nil
		}
	}
	return []conn.ReceiveFunc{receive}, socket.LocalAddr().(*net.UDPAddr).AddrPort().Port(), nil
}

func (b *loopbackBind) Close() error {
	if socket := b.socket.Swap(nil); socket != nil {
		return socket.Close()
	}
	return nil
}

func (b *loopbackBind) Send(bufs [][]byte, endpoint conn.Endpoint) error {
	to, ok := endpoint.(*conn.StdNetEndpoint)
	if !ok || to.Addr() != localhost {
		return conn.ErrWrongEndpointType
	}
	socket := b.socket.Load()
	if socket == nil {
		return net.ErrClosed
	}
	if b.drop.Load() {
		return nil
	}
	for _, buf := range bufs {
		if _, err := socket.WriteToUDPAddrPort(buf, to.AddrPort); err != nil {
			return err
		}
	}
	return nil
}

func (*loopbackBind) ParseEndpoint(s string) (conn.Endpoint, error) {
	addr, err := netip.ParseAddrPort(s)
	if err != nil || addr.Addr() != localhost || addr.Port() == 0 {
		return nil, errors.New("expected a loopback UDP endpoint")
	}
	return &conn.StdNetEndpoint{AddrPort: addr}, nil
}

func (*loopbackBind) BatchSize() int       { return 1 }
func (*loopbackBind) SetMark(uint32) error { return errors.ErrUnsupported }
