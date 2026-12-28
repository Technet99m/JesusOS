package main

import (
	"bytes"
	"os"
	"testing"
	"time"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/tun"
)

func TestChannel(t *testing.T) {
	pair, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer unix.Close(pair[1])
	if err := unix.SetNonblock(pair[0], true); err != nil {
		t.Fatal(err)
	}
	v := &channelTun{file: os.NewFile(uintptr(pair[0]), "channel"), events: make(chan tun.Event)}
	defer v.Close()
	data := []byte{0, 0, 1, 2, 3}
	if n, err := v.Write([][]byte{data}, 2); err != nil || n != 1 {
		t.Fatal("write failed")
	}
	buf := make([]byte, 8)
	if n, err := unix.Read(pair[1], buf); err != nil || !bytes.Equal(buf[:n], data[2:]) {
		t.Fatal("wrong payload")
	}
	done := make(chan struct{})
	go func() { v.Read([][]byte{buf}, []int{0}, 2); close(done) }()
	v.Close()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("blocked in device close")
	}
}

func TestCounters(t *testing.T) {
	h, tx, rx := counters("private_key=0000\nlast_handshake_time_sec=30\nrx_bytes=3\ntx_bytes=1\nlast_handshake_time_sec=20\nrx_bytes=5\ntx_bytes=7\n")
	if h != 30 || tx != 8 || rx != 8 {
		t.Fatal("wrong totals")
	}
}
