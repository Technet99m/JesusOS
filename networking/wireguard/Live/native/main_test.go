package main

import (
	"bytes"
	"errors"
	"os"
	"runtime"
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
	defer v.file.Close()
	data := []byte{0, 0, 1, 2, 3}
	if n, err := v.Write([][]byte{data}, 2); err != nil || n != 1 {
		t.Fatal("write failed")
	}
	buf := make([]byte, 8)
	if n, err := unix.Read(pair[1], buf); err != nil || !bytes.Equal(buf[:n], data[2:]) {
		t.Fatal("wrong payload")
	}
	// A start signal alone races with Close before the first read. Observe
	// the reader parked on the empty socket before testing cancellation.
	done := make(chan error, 1)
	go func() { _, err := v.Read([][]byte{buf}, []int{0}, 2); done <- err }()
	deadline := time.Now().Add(5 * time.Second)
	stacks := make([]byte, 64<<10)
	for {
		n := runtime.Stack(stacks, true)
		parked := false
		for _, stack := range bytes.Split(stacks[:n], []byte("\n\n")) {
			if bytes.Contains(stack, []byte("[IO wait")) && bytes.Contains(stack, []byte("(*channelTun).Read(")) {
				parked = true
				break
			}
		}
		if parked {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("reader never blocked in channelTun.Read")
		}
		if n == len(stacks) {
			stacks = make([]byte, 2*n)
		}
		runtime.Gosched()
	}
	closed := make(chan error, 1)
	go func() { closed <- v.Close() }()
	select {
	case err := <-closed:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("Close did not return")
	}
	select {
	case err := <-done:
		if !errors.Is(err, os.ErrClosed) {
			t.Fatalf("blocked read returned %v, want closed file", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("Close did not interrupt the reader")
	}
}

func TestCounters(t *testing.T) {
	h, tx, rx := counters("private_key=0000\nlast_handshake_time_sec=30\nrx_bytes=3\ntx_bytes=1\nlast_handshake_time_sec=20\nrx_bytes=5\ntx_bytes=7\n")
	if h != 30 || tx != 8 || rx != 8 {
		t.Fatal("wrong totals")
	}
}
