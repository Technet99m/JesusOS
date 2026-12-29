//go:build linux && !android

package main

import (
	"bytes"
	"crypto/ecdh"
	"crypto/rand"
	"fmt"
	"net"
	"os"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

// Exercise the actual channel and dual-stack bind on both sides. Unlike
// Android's VpnService there is no routing or socket protection on this host.
type endpoint struct {
	*instance
	channel *os.File
	tx, rx  int64
}

func openEndpoint(t *testing.T) *endpoint {
	t.Helper()
	pair, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_SEQPACKET|unix.SOCK_NONBLOCK, 0)
	if err != nil {
		t.Fatal(err)
	}
	channel := os.NewFile(uintptr(pair[1]), "test")
	t.Cleanup(func() { channel.Close() })
	v, err := openDevice(pair[0], 0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(v.dev.Close)
	return &endpoint{instance: v, channel: channel}
}

func (e *endpoint) state(t *testing.T) string {
	t.Helper()
	raw, err := e.dev.IpcGet()
	if err != nil {
		t.Fatal("cannot read WireGuard state")
	}
	return raw
}

func (e *endpoint) progress(t *testing.T) {
	t.Helper()
	handshake, tx, rx := counters(e.state(t))
	if handshake == 0 || tx <= e.tx || rx <= e.rx {
		t.Fatal("missing handshake or stalled counters")
	}
	e.tx, e.rx = tx, rx
}

func (e *endpoint) send(t *testing.T, to *endpoint, packet []byte) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	if e.channel.SetWriteDeadline(deadline) != nil || to.channel.SetReadDeadline(deadline) != nil {
		t.Fatal("cannot bound packet exchange")
	}
	if _, err := e.channel.Write(packet); err != nil {
		t.Fatal(err)
	}
	var got [128]byte
	n, err := to.channel.Read(got[:])
	if err != nil || !bytes.Equal(got[:n], packet) {
		t.Fatalf("packet delivery failed: %v", err)
	}
}

type link struct {
	client, peer *endpoint
	config       string
	id           byte
}

func connect(t *testing.T, id byte) link {
	t.Helper()
	peer := openEndpoint(t)
	var port int
	for _, line := range strings.Split(peer.state(t), "\n") {
		if _, err := fmt.Sscanf(line, "listen_port=%d", &port); err == nil {
			break
		}
	}
	if port == 0 {
		t.Fatal("missing peer port")
	}
	clientKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	peerKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	format := "private_key=%x\npublic_key=%x\nallowed_ip=10.73.%d.0/24\nallowed_ip=fd73:%x::/64\n"
	if peer.dev.IpcSet(fmt.Sprintf(format, peerKey.Bytes(), clientKey.PublicKey().Bytes(), id, id)) != nil {
		t.Fatal("peer configuration failed")
	}
	config := fmt.Sprintf(format, clientKey.Bytes(), peerKey.PublicKey().Bytes(), id, id)
	l := link{peer: peer, config: config + fmt.Sprintf("endpoint=127.0.0.1:%d\n", port), id: id}
	l.restart(t)
	return l
}

func (l *link) restart(t *testing.T) {
	t.Helper()
	l.client = openEndpoint(t)
	if l.client.dev.IpcSet(l.config) != nil {
		t.Fatal("client configuration failed")
	}
}

func (l *link) exchange(t *testing.T, round byte) {
	t.Helper()
	// Minimal inner IP datagrams. Include the tunnel and round in each
	// direction to detect misdelivery or an old queued packet.
	v4 := []byte{0x45, 0, 0, 21, 0, 0, 0, 0, 64, 253, 0, 0, 10, 73, l.id, 2, 10, 73, l.id, 1, round}
	v6 := make([]byte, 41)
	v6[0], v6[5], v6[6], v6[7], v6[40] = 0x60, 1, 253, 64, round
	for _, start := range []int{8, 24} {
		copy(v6[start:], []byte{0xfd, 0x73, 0, l.id})
	}
	v6[23], v6[39] = 1, 2
	l.client.send(t, l.peer, v4)
	l.peer.send(t, l.client, v6)
	l.client.progress(t)
	l.peer.progress(t)
}

func TestIndependentDevices(t *testing.T) {
	if os.Getenv("WG_TEST_LOOPBACK") != "1" {
		t.Skip("run in an isolated network namespace with only loopback")
	}
	ifaces, err := net.Interfaces()
	if err != nil || len(ifaces) != 1 || ifaces[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("requires an isolated loopback network")
	}
	var links [4]link
	for i := range links {
		links[i] = connect(t, byte(i+1))
		links[i].exchange(t, 0)
	}
	for i := range links {
		target := &links[i]
		target.client.dev.Close()
		watch := []unix.PollFd{{Fd: int32(target.client.channel.Fd()), Events: unix.POLLIN}}
		if n, err := unix.Poll(watch, 1000); err != nil || n != 1 || watch[0].Revents&unix.POLLHUP == 0 {
			t.Fatal("failed device did not signal hangup")
		}
		for j := range links {
			if j != i {
				links[j].exchange(t, byte(i+1))
			}
		}
		target.restart(t)
		target.exchange(t, byte(i+1))
		t.Logf("device %d recovered, three siblings advanced", i+1)
	}
}
