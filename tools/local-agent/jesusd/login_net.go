package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/pem"
	"io"
	"net"
	"net/netip"
	"net/textproto"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Codex is a static Linux program. It looks for /etc/resolv.conf and a Linux CA bundle,
// and Android has neither. So Codex gets Android's CA certificates in one file, and
// reaches OpenAI through a relay in this process, which asks Android's resolver. The
// relay sees only TLS that it cannot read.

const (
	dnsSocket     = "/dev/socket/dnsproxyd"
	maxRelays     = 16
	maxProxyHead  = 16 << 10
	maxAddresses  = 32
	maxBundle     = 4 << 20
	connectTime   = 10 * time.Second
	resolveTime   = 15 * time.Second
	proxyHeadTime = 10 * time.Second
	patience      = 2 * time.Minute
	dialPause     = time.Second
)

// relayHosts serve the sign-in and the account's workspace, which Codex looks up before
// it accepts the sign-in.
var relayHosts = map[string]bool{"auth.openai.com": true, "chatgpt.com": true}

// startRelay serves CONNECT to port 443 of relayHosts on loopback until ctx ends, and returns its
// URL. Other apps can reach the port, so the URL has a password.
func startRelay(ctx context.Context, dial func(context.Context, string) (net.Conn, error)) (string, error) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", errLogin
	}
	context.AfterFunc(ctx, func() { l.Close() })
	password := secret()
	want := "Basic " + base64.StdEncoding.EncodeToString([]byte("jesusd:"+password))
	slots := make(chan struct{}, maxRelays)
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			if ctx.Err() != nil {
				c.Close()
				return
			}
			select {
			case slots <- struct{}{}:
				go func() {
					defer func() { <-slots }()
					relay(ctx, c, want, dial)
				}()
			default:
				c.Close()
			}
		}
	}()
	return "http://jesusd:" + password + "@" + l.Addr().String(), nil
}

func relay(ctx context.Context, c net.Conn, want string, dial func(context.Context, string) (net.Conn, error)) {
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	c.SetDeadline(time.Now().Add(proxyHeadTime))
	head := &io.LimitedReader{R: c, N: maxProxyHead}
	buffered := bufio.NewReader(head)
	r := textproto.NewReader(buffered)
	line, err := r.ReadLine()
	if err != nil {
		return
	}
	header, err := r.ReadMIMEHeader()
	if err != nil {
		return
	}
	host, connect := strings.CutPrefix(line, "CONNECT ")
	host, tls := strings.CutSuffix(host, ":443 HTTP/1.1")
	if subtle.ConstantTimeCompare([]byte(header.Get("Proxy-Authorization")), []byte(want)) != 1 ||
		!connect || !tls || !relayHosts[host] {
		io.WriteString(c, "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
		return
	}
	if ctx.Err() != nil {
		return
	}
	up, err := dial(ctx, host)
	c.SetDeadline(time.Time{})
	if err != nil {
		io.WriteString(c, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
		return
	}
	defer up.Close()
	defer context.AfterFunc(ctx, func() { up.Close() })()
	if _, err := io.WriteString(c, "HTTP/1.1 200 OK\r\n\r\n"); err != nil {
		return
	}
	head.N = 1<<63 - 1 // the limit was for the request only
	go func() {
		io.Copy(up, buffered)
		up.Close()
	}()
	io.Copy(c, up)
}

// patientDial keeps trying while the network is away. Codex 0.180.0 ends a login, and with
// it the code that the user is typing, at the first poll that fails. It waits for a slow
// proxy, though.
func (a *account) patientDial(ctx context.Context, host string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, patience)
	defer cancel()
	for first := true; ; first = false {
		c, err := a.dial(ctx, host)
		if err == nil {
			return c, nil
		}
		if s, ok := err.(stage); ok && first && ctx.Err() == nil {
			a.tell(s)
		}
		select {
		case <-ctx.Done():
			return nil, errLogin
		case <-time.After(dialPause):
		}
	}
}

// dialAndroid connects to port 443 of host over the phone's default network.
func dialAndroid(ctx context.Context, host string) (net.Conn, error) {
	addresses, err := resolveAndroid(ctx, dnsSocket, host)
	if err != nil {
		return nil, stage("name lookup failed")
	}
	d := net.Dialer{Timeout: connectTime}
	for _, a := range addresses { // Android has sorted them
		if c, err := d.DialContext(ctx, "tcp", netip.AddrPortFrom(a, 443).String()); err == nil {
			return c, nil
		}
	}
	return nil, stage("no connection")
}

// resolveAndroid asks netd as bionic's android_getaddrinfo_proxy does. This follows
// Private DNS and the network that Android chose.
func resolveAndroid(ctx context.Context, socket, host string) ([]netip.Addr, error) {
	ctx, cancel := context.WithTimeout(ctx, resolveTime)
	defer cancel()
	c, err := (&net.Dialer{}).DialContext(ctx, "unix", socket)
	if err != nil {
		return nil, errLogin
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	// Flags AI_ADDRCONFIG, any family, SOCK_STREAM, any protocol, default network.
	if _, err := io.WriteString(c, "getaddrinfo "+host+" 443 1024 0 1 0 0\x00"); err != nil {
		return nil, errLogin
	}
	r := bufio.NewReader(io.LimitReader(c, 64<<10))
	status := make([]byte, 4)
	if _, err := io.ReadFull(r, status); err != nil || string(status) != "222\x00" {
		return nil, errLogin
	}
	failed := false
	number := func() uint32 {
		var b [4]byte
		if _, err := io.ReadFull(r, b[:]); err != nil {
			failed = true
		}
		return binary.BigEndian.Uint32(b[:])
	}
	data := func(limit uint32) []byte {
		n := number()
		if failed || n > limit {
			failed = true
			return nil
		}
		b := make([]byte, n)
		if _, err := io.ReadFull(r, b); err != nil {
			failed = true
		}
		return b
	}
	var found []netip.Addr
	for number() != 0 && !failed && len(found) < maxAddresses {
		for range 4 { // flags, family, type, protocol
			number()
		}
		address := data(128) // struct sockaddr
		data(1 << 10)        // canonical name
		if failed || len(address) < 2 {
			return nil, errLogin
		}
		switch family := binary.LittleEndian.Uint16(address); {
		case family == 2 && len(address) >= 8:
			found = append(found, netip.AddrFrom4([4]byte(address[4:8])))
		case family == 10 && len(address) >= 24:
			found = append(found, netip.AddrFrom16([16]byte(address[8:24])))
		}
	}
	if failed || len(found) == 0 {
		return nil, errLogin
	}
	return found, nil
}

// writeCertificates puts the CA certificates of the first usable directory in one PEM
// file. Android's files also contain text, which is left out.
func writeCertificates(path string, dirs []string) error {
	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		var out bytes.Buffer
		for _, e := range entries {
			if !e.Type().IsRegular() || strings.HasPrefix(e.Name(), ".") {
				continue
			}
			rest, err := os.ReadFile(filepath.Join(dir, e.Name()))
			if err != nil {
				return errLogin
			}
			for block, rest := pem.Decode(rest); block != nil; block, rest = pem.Decode(rest) {
				if block.Type == "CERTIFICATE" {
					pem.Encode(&out, &pem.Block{Type: block.Type, Bytes: block.Bytes})
				}
			}
		}
		if out.Len() == 0 {
			continue
		}
		fresh := path + ".new"
		if out.Len() > maxBundle || os.WriteFile(fresh, out.Bytes(), 0o600) != nil || os.Rename(fresh, path) != nil {
			return errLogin
		}
		return nil
	}
	return errLogin
}
