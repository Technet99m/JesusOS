package main

import (
	"bufio"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"syscall"
	"time"
)

const (
	wantVersion = "0.1.18"
	host        = "127.0.0.1"
)

type config struct {
	bin, base, home, tmp, work string
	secret                     string
	port                       int
}

var secretForm = regexp.MustCompile(`^[0-9a-f]{64}$`)

func loadConfig(env func(string) string) (config, error) {
	c := config{bin: env("T3_BIN"), base: env("T3_BASE_DIR"), home: env("HOME"),
		tmp: env("TMPDIR"), work: env("T3_WORK"), secret: env("T3_READINESS_SECRET")}
	port, err := strconv.Atoi(env("T3_PORT"))
	if err != nil || port < 1024 || port > 65535 || !secretForm.MatchString(c.secret) {
		return c, errConfig
	}
	c.port = port
	if c.tmp == "" {
		c.tmp = c.home
	}
	for _, p := range []string{c.bin, c.base, c.home, c.tmp, c.work} {
		if !filepath.IsAbs(p) || filepath.Clean(p) != p {
			return c, errConfig
		}
	}
	if c.base == c.home || c.base == c.work || c.home == c.work {
		return c, errConfig
	}
	for _, p := range []string{c.base, c.home, c.tmp, c.work} {
		st, err := os.Lstat(p)
		if err != nil || !st.IsDir() || int(st.Sys().(*syscall.Stat_t).Uid) != os.Getuid() || !unshared(st) {
			return c, errConfig
		}
	}
	// The system may own the binary, but nobody else may be able to change it.
	st, err := os.Stat(c.bin)
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm()&0o111 == 0 || !unshared(st) {
		return c, errConfig
	}
	// Android reaches app data through links. Use one spelling for the project.
	if c.work, err = filepath.EvalSymlinks(c.work); err != nil {
		return c, errConfig
	}
	return c, nil
}

// unshared allows group write only for our own group: Android's app directories have it.
func unshared(st os.FileInfo) bool {
	perm := st.Mode().Perm()
	return perm&0o002 == 0 &&
		(perm&0o020 == 0 || int(st.Sys().(*syscall.Stat_t).Gid) == os.Getgid())
}

// dial connects and makes the server prove, on this very connection, that it holds the
// secret its parent gave it at startup. Credentials are only ever written to connections
// made here, so another app that took the port sees one random challenge and no more.
func dial(ctx context.Context, c config) (net.Conn, error) {
	d := net.Dialer{Timeout: 5 * time.Second}
	conn, err := d.DialContext(ctx, "tcp4", fmt.Sprintf("%s:%d", host, c.port))
	if err != nil {
		return nil, errUnavailable
	}
	if err := prove(conn, c); err != nil {
		conn.Close()
		return nil, err
	}
	return conn, nil
}

// prove uses T3's desktop readiness check: HMAC-SHA256 over a challenge, in hex.
func prove(conn net.Conn, c config) error {
	conn.SetDeadline(time.Now().Add(10 * time.Second))
	var nonce [32]byte
	rand.Read(nonce[:])
	challenge := hex.EncodeToString(nonce[:])
	if _, err := fmt.Fprintf(conn, "GET /.well-known/t3/desktop-readiness?challenge=%s HTTP/1.1\r\nHost: %s:%d\r\n\r\n",
		challenge, host, c.port); err != nil {
		return errUnavailable
	}
	r := bufio.NewReader(io.LimitReader(conn, 16<<10))
	resp, err := http.ReadResponse(r, nil)
	if err != nil {
		return errUnavailable
	}
	if resp.StatusCode == http.StatusServiceUnavailable {
		return errUnavailable // T3 answers this until it has started
	}
	got, err := io.ReadAll(resp.Body)
	mac := hmac.New(sha256.New, []byte(c.secret))
	mac.Write([]byte("t3-desktop-readiness:" + challenge))
	want := hex.EncodeToString(mac.Sum(nil))
	// Close means that the connection cannot be reused; leftover bytes that it was abused.
	if err != nil || resp.StatusCode != http.StatusOK || resp.Close || r.Buffered() != 0 ||
		!hmac.Equal(got, []byte(want)) {
		return errUntrusted
	}
	return conn.SetDeadline(time.Time{})
}
