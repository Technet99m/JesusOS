// The product authenticates the controller by its dedicated Android socket
// label and owner app UID. The isolated lab launcher supplies a numeric pin.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

// Room for 2000 UTF-16 units of typed text even if JSON escapes each as \uXXXX.
const maxRequest = 16 << 10

const endpoint = "@org.jesusos.phoneagent.v1"

// Outside the valid Android UID range. An explicit --android never falls back
// to the lab pin when the SELinux check fails.
const androidPeer uint32 = ^uint32(0)

func controllerUID(args []string) (uint32, error) {
	var value string
	switch {
	case len(args) == 1 && args[0] == "--android":
		return androidPeer, nil
	case len(args) == 0:
		pin, err := os.ReadFile("/etc/jesusos-phone-uid")
		if err != nil {
			return 0, err
		}
		value = strings.TrimSpace(string(pin))
	case len(args) == 2 && args[0] == "--controller-uid":
		value = args[1]
	default:
		return 0, errors.New("invalid launcher options")
	}
	uid, err := strconv.ParseUint(value, 10, 32)
	if err != nil || len(value) != 5 || uid < 10000 || uid > 19999 {
		return 0, errors.New("invalid Android UID")
	}
	return uint32(uid), nil
}

// For a connected Unix stream, SELinux gives the accepted socket the
// listener's type and the connecting runtime's MLS level (s0). SO_PEERCRED
// still identifies the owner app independently of the socket label.
func matchesController(uid uint32, label string) bool {
	return uid >= 10000 && uid <= 19999 && strings.TrimSuffix(label, "\x00") == "u:r:jesus_phone:s0"
}

func androidController(fd uintptr, uid uint32) bool {
	var label [128]byte
	size := uint32(len(label))
	_, _, errno := syscall.Syscall6(syscall.SYS_GETSOCKOPT, fd, syscall.SOL_SOCKET, syscall.SO_PEERSEC,
		uintptr(unsafe.Pointer(&label[0])), uintptr(unsafe.Pointer(&size)), 0)
	return errno == 0 && size <= uint32(len(label)) && matchesController(uid, string(label[:size]))
}

// The trusted launcher selects the grant. Never take it from an MCP argument
// or include it in an observation.
func query(ctx context.Context, address string, uid uint32, request json.RawMessage, taskID string) (json.RawMessage, error) {
	if taskID != "" {
		var fields map[string]json.RawMessage
		if !uuid.MatchString(taskID) || json.Unmarshal(request, &fields) != nil || fields == nil || fields["taskId"] != nil {
			return nil, errors.New("invalid grant")
		}
		fields["taskId"], _ = json.Marshal(taskID)
		request, _ = encode(fields)
	}
	raw, _, err := exchange(ctx, address, uid, request, 20*time.Second, 8<<20)
	return raw, err
}

// dial connects to the controller and checks that it really is the controller. Call end when
// done with it.
func dial(ctx context.Context, address string, uid uint32, timeout time.Duration) (c *net.UnixConn, end func(), err error) {
	dialer := net.Dialer{Timeout: 2 * time.Second}
	conn, err := dialer.DialContext(ctx, "unix", address)
	if err != nil {
		return nil, nil, err
	}
	trusted := false
	defer func() {
		if !trusted {
			conn.Close()
		}
	}()
	if err = conn.SetDeadline(time.Now().Add(timeout)); err != nil {
		return nil, nil, err
	}
	raw, err := conn.(*net.UnixConn).SyscallConn()
	if err != nil {
		return nil, nil, err
	}
	err = raw.Control(func(fd uintptr) {
		peer, err := syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
		if err != nil || peer == nil {
			return
		}
		if uid == androidPeer {
			trusted = androidController(fd, peer.Uid)
		} else {
			trusted = peer.Uid == uid
		}
	})
	if err != nil || !trusted {
		trusted = false
		return nil, nil, errors.New("unexpected Android peer")
	}
	stop := context.AfterFunc(ctx, func() { conn.SetDeadline(time.Unix(1, 0)) })
	return conn.(*net.UnixConn), func() { stop(); conn.Close() }, nil
}

// exchange checks the peer before it sends anything. sent reports whether the peer may
// have received the request, so that a lost answer is not taken for a refusal.
func exchange(ctx context.Context, address string, uid uint32, request json.RawMessage, timeout time.Duration, limit int) (reply json.RawMessage, sent bool, err error) {
	if len(request) > maxRequest || !json.Valid(request) || bytes.ContainsAny(request, "\r\n") {
		return nil, false, errors.New("invalid request")
	}
	c, end, err := dial(ctx, address, uid, timeout)
	if err != nil {
		return nil, false, err
	}
	defer end()
	if _, err = c.Write(append(bytes.Clone(request), '\n')); err != nil {
		return nil, true, err
	}
	data, err := io.ReadAll(io.LimitReader(c, int64(limit)+1))
	if err != nil || len(data) > limit || !json.Valid(data) {
		return nil, true, errors.New("invalid Android reply")
	}
	return json.RawMessage(bytes.TrimSpace(data)), true, nil
}
