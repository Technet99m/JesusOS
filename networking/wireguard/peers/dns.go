package main

import (
	"bytes"
	"net"
	"net/netip"
	"sync/atomic"
)

// Only answer a single, fixed DNS question on each private netstack. Never
// forward queries or bind a resolver on any host interface.
func question(addr netip.Addr) []byte {
	q := []byte("\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x05probe\x07invalid\x00\x00\x01\x00\x01")
	if addr.Is6() {
		q[len(q)-3] = 28
	}
	return q
}

func serveDNS(conn net.PacketConn, addr netip.Addr, count *atomic.Uint64) {
	body := question(addr)
	buf := make([]byte, 512)
	for {
		n, remote, err := conn.ReadFrom(buf)
		if err != nil {
			return
		}
		if n != len(body)+2 || !bytes.Equal(buf[2:n], body) {
			continue
		}
		// Echo the transaction ID and question. One authoritative, zero-TTL
		// IN answer whose owner points at the question name (offset 12).
		buf[2] = 0x85
		buf[7] = 1
		reply := append(buf[:n], 0xc0, 12)
		reply = append(reply, body[len(body)-4:]...)
		reply = append(reply, 0, 0, 0, 0, 0, byte(addr.BitLen()/8))
		reply = append(reply, addr.AsSlice()...)
		if _, err := conn.WriteTo(reply, remote); err == nil {
			count.Add(1)
		}
	}
}
