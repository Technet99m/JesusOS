// Android owns the only kernel TUN. Each wireguard-go device gets one end
// of a private, packet-preserving socket pair instead.
package main

import (
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"sync"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
)

type channelTun struct {
	file   *os.File
	events chan tun.Event
	once   sync.Once
}

func (t *channelTun) File() *os.File           { return t.file }
func (t *channelTun) Name() (string, error)    { return "profile", nil }
func (t *channelTun) MTU() (int, error)        { return 1280, nil }
func (t *channelTun) BatchSize() int           { return 1 }
func (t *channelTun) Events() <-chan tun.Event { return t.events }
func (t *channelTun) Close() error {
	t.once.Do(func() { t.file.Close(); close(t.events) })
	return nil
}
func (t *channelTun) Read(b [][]byte, sizes []int, offset int) (int, error) {
	n, err := t.file.Read(b[0][offset:])
	if err != nil {
		return 0, err
	}
	sizes[0] = n
	return 1, nil
}
func (t *channelTun) Write(b [][]byte, offset int) (int, error) {
	raw, err := t.file.SyscallConn()
	if err != nil {
		return 0, err
	}
	for i, p := range b {
		// A full queue on one tunnel must never stall teardown or another tunnel.
		var writeErr error
		if err := raw.Control(func(fd uintptr) { _, writeErr = unix.Write(int(fd), p[offset:]) }); err != nil {
			return i, err
		}
		if writeErr != nil {
			return i, writeErr
		}
	}
	return len(b), nil
}

// The Android descriptor accessors assume both sockets exist. Fail closed
// on a platform where the standard bind could open just one family.
type dualBind struct{ *conn.StdNetBind }

func (b dualBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	fns, actual, err := b.StdNetBind.Open(port)
	if err == nil && len(fns) != 2 {
		b.Close()
		return nil, 0, errors.New("both socket families required")
	}
	return fns, actual, err
}

type instance struct {
	dev  *device.Device
	bind *conn.StdNetBind
}

func openDevice(fd, port int) (*instance, error) {
	if unix.SetNonblock(fd, true) != nil {
		unix.Close(fd)
		return nil, errors.New("invalid channel")
	}
	t := &channelTun{file: os.NewFile(uintptr(fd), "channel"), events: make(chan tun.Event)}
	bind := conn.NewStdNetBind().(*conn.StdNetBind)
	dev := device.NewDevice(t, dualBind{bind}, device.NewLogger(device.LogLevelSilent, ""))
	// No peer, endpoint or keepalive exists until Java has protected both sockets.
	if dev.IpcSet(fmt.Sprintf("listen_port=%d\n", port)) != nil || dev.Up() != nil {
		dev.Close()
		return nil, errors.New("cannot open sockets")
	}
	return &instance{dev, bind}, nil
}

func counters(raw string) (handshake, tx, rx int64) {
	for _, line := range strings.Split(raw, "\n") {
		k, v, _ := strings.Cut(line, "=")
		switch k {
		case "last_handshake_time_sec", "rx_bytes", "tx_bytes":
			n, err := strconv.ParseInt(v, 10, 64)
			if err != nil || n < 0 {
				continue
			}
			switch k {
			case "last_handshake_time_sec":
				handshake = max(handshake, n)
			case "rx_bytes":
				rx += n
			case "tx_bytes":
				tx += n
			}
		}
	}
	return
}

func main() {}
