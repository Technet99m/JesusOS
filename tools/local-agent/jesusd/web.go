package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"syscall"
	"time"
)

// See web.md for the contract and the reasons.

const (
	webCookie     = "__Host-jesusd"
	webTime       = 60 * time.Second
	webSessionTTL = 48 * time.Hour
	webRenew      = 12 * time.Hour // leaves an open page at least 36 hours
	maxWebConns   = 64
)

// web is the TLS gateway to T3's own web UI. It lives as long as jesusd, so no other app
// can take its port while the certificate and the cookie are worth anything.
type web struct {
	d           *daemon
	origin      string // https://127.x.y.z:port
	cookie      string // the value that Android gives to its WebView
	certificate string // SHA-256 of the DER certificate, in hex
	server      *http.Server
	transport   *http.Transport

	mu      sync.Mutex
	token   string // T3's session; it never leaves jesusd
	session string
	issued  time.Time
}

// IndexedDB and drafts belong to a web origin. Keep the origin across restarts,
// but never persist the TLS key, pin or cookie. Don't move to another origin if
// the address is occupied. Cookies ignore ports, so avoid the common 127.0.0.1.
func (d *daemon) listenWeb() (net.Listener, error) {
	file := filepath.Join(d.base, "web-address")
	if st, err := os.Lstat(file); err == nil {
		if !st.Mode().IsRegular() || st.Mode().Perm() != 0600 || st.Size() > 64 {
			return nil, errLogin
		}
		data, err := os.ReadFile(file)
		if err != nil {
			return nil, err
		}
		addr, err := netip.ParseAddrPort(string(data))
		if err != nil || !addr.Addr().Is4() || !addr.Addr().IsLoopback() || addr.Addr().As4()[1] == 0 || addr.Port() < 10000 || addr.Port() >= 30000 {
			return nil, errLogin
		}
		return net.Listen("tcp4", addr.String())
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	var r [5]byte
	rand.Read(r[:])
	ip := net.IPv4(127, 1+r[0]%254, r[1], 1+r[2]%254)
	port := 10000 + (int(r[3])*256+int(r[4]))%20000
	l, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: ip, Port: port})
	if err != nil {
		return nil, err
	}
	if err := publish(file, []byte(l.Addr().String())); err != nil {
		l.Close()
		return nil, err
	}
	return l, nil
}

func (d *daemon) startWeb() (*web, error) {
	l, err := d.listenWeb()
	if err != nil {
		return nil, err
	}
	cert, print, err := webCertificate(l.Addr().(*net.TCPAddr).IP)
	if err != nil {
		l.Close()
		return nil, err
	}
	w := &web{d: d, origin: "https://" + l.Addr().String(), cookie: secret(), certificate: print}
	w.transport = &http.Transport{DisableCompression: true, MaxIdleConnsPerHost: 16, IdleConnTimeout: time.Minute,
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) { return d.dialT3(ctx) }}
	quiet := log.New(io.Discard, "", 0) // errors quote addresses and paths
	backend := fmt.Sprintf("127.0.0.1:%d", d.port)
	proxy := &httputil.ReverseProxy{Transport: w.transport, ErrorLog: quiet, FlushInterval: -1,
		Rewrite: func(p *httputil.ProxyRequest) {
			p.Out.URL.Scheme, p.Out.URL.Host, p.Out.Host = "http", backend, backend
			p.Out.Header.Del("Cookie")
			w.mu.Lock()
			p.Out.Header.Set("Authorization", "Bearer "+w.token)
			w.mu.Unlock()
			if p.Out.Header.Get("Origin") != "" {
				p.Out.Header.Set("Origin", "http://"+backend)
			}
			p.Out.Header.Del("Referer")
		},
		ModifyResponse: func(r *http.Response) error {
			r.Header.Del("Set-Cookie")
			r.Header.Set("Referrer-Policy", "no-referrer")
			return nil
		},
		ErrorHandler: func(rw http.ResponseWriter, _ *http.Request, _ error) { rw.WriteHeader(http.StatusBadGateway) },
	}
	w.server = &http.Server{ErrorLog: quiet, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute,
		MaxHeaderBytes: 64 << 10,
		TLSConfig:      &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS13},
		// WebSocket upgrades need HTTP/1.1.
		TLSNextProto: map[string]func(*http.Server, *tls.Conn, http.Handler){},
		Handler: http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
			if !w.admits(r) {
				rw.WriteHeader(http.StatusForbidden)
				return
			}
			proxy.ServeHTTP(rw, r)
		})}
	go w.server.ServeTLS(&limitedListener{l, make(chan struct{}, maxWebConns)}, "", "")
	return w, nil
}

// admits accepts only our WebView, and only requests that our own page makes.
func (w *web) admits(r *http.Request) bool {
	if "https://"+r.Host != w.origin {
		return false
	}
	if o := r.Header.Get("Origin"); o != "" && o != w.origin {
		return false
	}
	cookies := r.CookiesNamed(webCookie)
	return len(cookies) == 1 && subtle.ConstantTimeCompare([]byte(cookies[0].Value), []byte(w.cookie)) == 1
}

// limitedListener closes connections above the limit, so another app that floods the port
// cannot use up jesusd's descriptors.
type limitedListener struct {
	net.Listener
	slots chan struct{}
}

type slotConn struct {
	net.Conn
	free func()
}

func (c *slotConn) Close() error { defer c.free(); return c.Conn.Close() }

func (l *limitedListener) Accept() (net.Conn, error) {
	for {
		c, err := l.Listener.Accept()
		if err != nil {
			return nil, err
		}
		select {
		case l.slots <- struct{}{}:
			return &slotConn{c, sync.OnceFunc(func() { <-l.slots })}, nil
		default:
			c.Close()
		}
	}
}

func webCertificate(ip net.IP) (tls.Certificate, string, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
	if err != nil {
		return tls.Certificate{}, "", err
	}
	now := time.Now()
	// The phone's clock may still jump. Android checks the hash, not the dates.
	t := &x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: "This phone"}, IPAddresses: []net.IP{ip},
		NotBefore: now.AddDate(-1, 0, 0), NotAfter: now.AddDate(1, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, BasicConstraintsValid: true}
	der, err := x509.CreateCertificate(rand.Reader, t, t, key.Public(), key)
	sum := sha256.Sum256(der)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, hex.EncodeToString(sum[:]), err
}

// open answers one web request, after T3 has shown that it serves its UI to our session.
func (w *web) open(ctx context.Context) []byte {
	if st, err := os.Stat(filepath.Join(filepath.Dir(w.d.t3), "client/index.html")); err != nil || !st.Mode().IsRegular() {
		return failure(errWebMissing)
	}
	ctx, cancel := context.WithTimeout(ctx, webTime)
	defer cancel()
	w.mu.Lock()
	fresh := w.token != "" && time.Since(w.issued) < webRenew
	w.mu.Unlock()
	if !fresh || !w.signedIn(ctx) {
		if err := w.issue(ctx); err != nil {
			return failure("auth_failed")
		}
		if !w.signedIn(ctx) {
			return failure(errUnavailable)
		}
	}
	page, ok := w.get(ctx, "/")
	if !ok || !bytes.Contains(page, []byte(`id="root"`)) {
		return failure(errUnavailable)
	}
	line, err := json.Marshal(map[string]string{"url": w.origin + "/",
		"cookie":            webCookie + "=" + w.cookie + "; Path=/; Secure; HttpOnly; SameSite=Strict",
		"certificateSha256": w.certificate})
	if err != nil {
		return failure(errInternal)
	}
	return append(line, '\n')
}

func (w *web) signedIn(ctx context.Context) bool {
	body, ok := w.get(ctx, "/api/auth/session")
	var s struct{ Authenticated bool }
	return ok && json.Unmarshal(body, &s) == nil && s.Authenticated
}

func (w *web) get(ctx context.Context, path string) ([]byte, bool) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d%s", w.d.port, path), nil)
	if err != nil {
		return nil, false
	}
	w.mu.Lock()
	req.Header.Set("Authorization", "Bearer "+w.token)
	w.mu.Unlock()
	resp, err := w.transport.RoundTrip(req)
	if err != nil {
		return nil, false
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	return body, err == nil && resp.StatusCode == http.StatusOK
}

// issue asks T3's own command for a session with the scopes that T3 gives its own clients.
func (w *web) issue(ctx context.Context) error {
	out, err := w.d.auth(ctx, "issue", "--ttl", fmt.Sprintf("%dh", int(webSessionTTL.Hours())), "--label", "This phone", "--json")
	var s struct{ SessionID, Token string }
	if err != nil || json.Unmarshal(out, &s) != nil || s.Token == "" || s.SessionID == "" || strings.HasPrefix(s.SessionID, "-") {
		return errLogin
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	w.token, w.session, w.issued = s.Token, s.SessionID, time.Now()
	return nil
}

// auth runs `t3 auth session`. The output is returned and never logged.
func (d *daemon) auth(ctx context.Context, action string, args ...string) ([]byte, error) {
	cmd := exec.CommandContext(ctx, d.t3, append([]string{"auth", "session", action, "--base-dir", d.base}, args...)...)
	cmd.Env, cmd.Dir = d.env(), d.work
	cmd.WaitDelay = 2 * time.Second
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	out := &bytes.Buffer{}
	cmd.Stdout = &limited{out, 64 << 10}
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	err := cmd.Run()
	return out.Bytes(), err
}

// close ends the gateway and, as far as time allows, T3's session. It expires anyway.
func (w *web) close() {
	w.server.Close()
	w.mu.Lock()
	session := w.session
	w.token, w.session = "", ""
	w.mu.Unlock()
	if session != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		w.d.auth(ctx, "revoke", session)
	}
	w.transport.CloseIdleConnections()
}

// dialT3 connects to T3 and makes it prove on this very connection that it holds the
// secret from its start, as t3bridge does. Only then may a credential follow.
func (d *daemon) dialT3(ctx context.Context) (net.Conn, error) {
	conn, err := (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, "tcp4", fmt.Sprintf("127.0.0.1:%d", d.port))
	if err != nil {
		return nil, err
	}
	if !d.proves(conn) {
		conn.Close()
		return nil, stage("server untrusted")
	}
	return conn, nil
}

func (d *daemon) proves(conn net.Conn) bool {
	conn.SetDeadline(time.Now().Add(10 * time.Second))
	challenge := secret()
	if _, err := fmt.Fprintf(conn, "GET /.well-known/t3/desktop-readiness?challenge=%s HTTP/1.1\r\nHost: 127.0.0.1:%d\r\n\r\n",
		challenge, d.port); err != nil {
		return false
	}
	r := bufio.NewReader(io.LimitReader(conn, 16<<10))
	resp, err := http.ReadResponse(r, nil)
	if err != nil {
		return false
	}
	got, err := io.ReadAll(resp.Body)
	mac := hmac.New(sha256.New, []byte(d.secret))
	mac.Write([]byte("t3-desktop-readiness:" + challenge))
	return err == nil && resp.StatusCode == http.StatusOK && !resp.Close && r.Buffered() == 0 &&
		hmac.Equal(got, []byte(hex.EncodeToString(mac.Sum(nil)))) && conn.SetDeadline(time.Time{}) == nil
}
