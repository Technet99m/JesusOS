// Linux guest only. A private root-owned file pins the UID of Android's signed
// controller. Android independently checks the connecting guest process's UID.
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const endpoint = "@org.jesusos.phoneagent.v1"

func exchange(request json.RawMessage) (json.RawMessage, error) {
	pin, err := os.ReadFile("/etc/jesusos-phone-uid")
	if err != nil {
		return nil, err
	}
	uid, err := strconv.ParseUint(strings.TrimSpace(string(pin)), 10, 32)
	if err != nil || uid < 10000 || uid > 19999 {
		return nil, errors.New("invalid Android UID")
	}
	return query(endpoint, uint32(uid), request)
}

func query(address string, uid uint32, request json.RawMessage) (json.RawMessage, error) {
	if len(request) > 4096 || !json.Valid(request) || bytes.ContainsAny(request, "\r\n") {
		return nil, errors.New("invalid request")
	}
	c, err := net.DialTimeout("unix", address, 2*time.Second)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	if err = c.SetDeadline(time.Now().Add(20 * time.Second)); err != nil {
		return nil, err
	}
	raw, err := c.(*net.UnixConn).SyscallConn()
	if err != nil {
		return nil, err
	}
	var peer *syscall.Ucred
	var peerErr error
	err = raw.Control(func(fd uintptr) {
		peer, peerErr = syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
	})
	if err != nil || peerErr != nil || peer == nil || peer.Uid != uid {
		return nil, errors.New("unexpected Android peer")
	}
	if _, err = c.Write(append(bytes.Clone(request), '\n')); err != nil {
		return nil, err
	}
	const limit = 8 << 20
	data, err := io.ReadAll(io.LimitReader(c, limit+1))
	if err != nil || len(data) > limit || !json.Valid(data) {
		return nil, errors.New("invalid Android reply")
	}
	return json.RawMessage(bytes.TrimSpace(data)), nil
}
