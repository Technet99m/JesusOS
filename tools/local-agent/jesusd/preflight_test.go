package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"io"
	"maps"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// preflightCA is a made-up certificate authority.
type preflightCA struct {
	cert *x509.Certificate
	key  *ecdsa.PrivateKey
}

func newPreflightCA(t *testing.T) preflightCA {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	c := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "preflight test"},
		NotBefore: time.Now().Add(-48 * time.Hour), NotAfter: time.Now().Add(time.Hour),
		IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, err := x509.CreateCertificate(rand.Reader, c, c, key.Public(), key)
	if err != nil {
		t.Fatal(err)
	}
	if c, err = x509.ParseCertificate(der); err != nil {
		t.Fatal(err)
	}
	return preflightCA{c, key}
}

func (a preflightCA) leaf(t *testing.T, host string, until time.Time) tls.Certificate {
	t.Helper()
	c := &x509.Certificate{SerialNumber: big.NewInt(2), DNSNames: []string{host},
		NotBefore: a.cert.NotBefore, NotAfter: until, KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, c, a.cert, a.key.Public(), a.key)
	if err != nil {
		t.Fatal(err)
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: a.key}
}

// store writes a directory as Android has it, with text beside the certificate.
func (a preflightCA) store(t *testing.T) string {
	t.Helper()
	dir := scratch(t)
	b := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: a.cert.Raw})
	if err := os.WriteFile(filepath.Join(dir, "0a1b2c3d.0"), append(b, "Certificate:\n    Data:\n"...), 0o600); err != nil {
		t.Fatal(err)
	}
	return dir
}

// serve accepts TLS on loopback. After a handshake it reports what the client then sent.
func (a preflightCA) serve(t *testing.T, config *tls.Config) (address string, sent chan string) {
	t.Helper()
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	sent = make(chan string, 8)
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				c.SetDeadline(time.Now().Add(5 * time.Second))
				s := tls.Server(c, config)
				if s.Handshake() == nil {
					b, _ := io.ReadAll(s)
					sent <- s.ConnectionState().ServerName + "|" + string(b)
				}
			}()
		}
	}()
	return l.Addr().String(), sent
}

const goodVersion = "echo codex-cli " + codexVersion + "\n"

func preflightDial(addresses map[string]string) func(context.Context, string) (net.Conn, error) {
	return func(ctx context.Context, host string) (net.Conn, error) {
		if addresses[host] == "" {
			return nil, errLogin
		}
		return (&net.Dialer{}).DialContext(ctx, "tcp4", addresses[host])
	}
}

func TestPreflightNetwork(t *testing.T) {
	const authHost, modelHost = "auth.openai.com", "chatgpt.com"
	ca, other := newPreflightCA(t), newPreflightCA(t)
	later := time.Now().Add(time.Hour)
	serve := func(a preflightCA, host string, until time.Time) (string, chan string) {
		return a.serve(t, &tls.Config{Certificates: []tls.Certificate{a.leaf(t, host, until)}})
	}
	auth, authSent := serve(ca, authHost, later)
	model, modelSent := serve(ca, modelHost, later)
	expired, _ := serve(ca, authHost, time.Now().Add(-time.Hour))
	forged, _ := serve(other, authHost, later)
	old, _ := ca.serve(t, &tls.Config{Certificates: []tls.Certificate{ca.leaf(t, authHost, later)}, MaxVersion: tls.VersionTLS11, MinVersion: tls.VersionTLS10})
	codex, store, empty := script(t, goodVersion), ca.store(t), scratch(t)

	for _, tt := range []struct {
		name          string
		auth, model   string
		certs         []string
		wantA, wantMo bool
	}{
		{"good", auth, model, []string{store}, true, true},
		{"later store", auth, model, []string{"/dev/null/none", empty, store}, true, true},
		{"only model", "", model, []string{store}, false, true},
		{"only auth", auth, "", []string{store}, true, false},
		{"swapped", model, auth, []string{store}, false, false},
		{"expired", expired, model, []string{store}, false, true},
		{"unknown issuer", forged, model, []string{store}, false, true},
		{"old TLS", old, model, []string{store}, false, true},
		{"no trust", auth, model, []string{empty}, false, false},
	} {
		p := preflightPlace{codex, tt.certs, preflightDial(map[string]string{authHost: tt.auth, modelHost: tt.model}), 10 * time.Second}
		want := map[string]bool{"auth": tt.wantA, "model": tt.wantMo, "runtime": true}
		if got := p.check(context.Background()); !maps.Equal(got, want) {
			t.Errorf("%s: %v", tt.name, got)
		}
	}
	// The handshake names the host, and nothing follows it.
	for host, sent := range map[string]chan string{authHost: authSent, modelHost: modelSent} {
		select {
		case got := <-sent:
			if got != host+"|" {
				t.Errorf("%s got %q", host, got)
			}
		case <-time.After(5 * time.Second):
			t.Errorf("%s got no handshake", host)
		}
	}
}

func TestPreflightRuntime(t *testing.T) {
	missing := filepath.Join(scratch(t), "none")
	for _, tt := range []struct {
		name, codex string
		want        bool
	}{
		{"good", script(t, `test "$*" = --version || exit 1`+"\n"+goodVersion), true},
		{"home", script(t, `test "$HOME$CODEX_HOME$PWD" = /dev/null/dev/null/ || exit 1`+"\n"+goodVersion), true},
		{"other version", script(t, "echo codex-cli 0.0.1\n"), false},
		{"fails", script(t, goodVersion+"exit 1\n"), false},
		{"more output", script(t, goodVersion+"echo more\n"), false},
		{"endless output", script(t, "exec /usr/bin/yes\n"), false},
		{"missing", missing, false},
	} {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		if got := (preflightPlace{codex: tt.codex}).runs(ctx); got != tt.want {
			t.Errorf("%s: %v", tt.name, got)
		}
		cancel()
	}
}

// Everything hangs: the server never answers, and Codex has a child that keeps its output open.
func TestPreflightIsBounded(t *testing.T) {
	l, err := net.Listen("tcp4", "127.0.0.1:0") // the kernel accepts, nobody answers
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	silent := l.Addr().String()
	for _, cancelled := range []bool{false, true} {
		pids := filepath.Join(scratch(t), "pids")
		p := preflightPlace{script(t, "/usr/bin/sleep 60 &\necho $$ $! > "+pids+"\nwait\n"), []string{newPreflightCA(t).store(t)},
			preflightDial(map[string]string{"auth.openai.com": silent, "chatgpt.com": silent}), time.Second}
		ctx, cancel := context.WithCancel(context.Background())
		if cancelled {
			p.limit = time.Minute
			time.AfterFunc(time.Second, cancel)
		}
		began := time.Now()
		got := p.check(ctx)
		cancel()
		if took := time.Since(began); took > 5*time.Second {
			t.Errorf("took %v", took)
		}
		if !maps.Equal(got, map[string]bool{"auth": false, "model": false, "runtime": false}) {
			t.Errorf("%v", got)
		}
		b, _ := os.ReadFile(pids)
		fields := strings.Fields(string(b))
		if len(fields) != 2 {
			t.Fatalf("pids %q", b)
		}
		for _, f := range fields {
			pid, _ := strconv.Atoi(f)
			for end := time.Now().Add(3 * time.Second); preflightRunning(pid); time.Sleep(20 * time.Millisecond) {
				if time.Now().After(end) {
					t.Errorf("%d still runs", pid)
					break
				}
			}
		}
	}
}

// preflightRunning ignores a dead process that init has not reaped yet.
func preflightRunning(pid int) bool {
	if syscall.Kill(pid, 0) != nil {
		return false
	}
	b, _ := os.ReadFile("/proc/" + strconv.Itoa(pid) + "/stat")
	_, state, _ := strings.Cut(string(b), ") ")
	return state != "" && state[0] != 'Z'
}

// TestPreflightRealCodex needs JESUSD_CODEX, the pinned Codex. The other checks have no
// network, so all it can reach is that program.
func TestPreflightRealCodex(t *testing.T) {
	codex := os.Getenv("JESUSD_CODEX")
	if codex == "" {
		t.Skip("JESUSD_CODEX is not set")
	}
	links, err := net.Interfaces()
	if err != nil || len(links) != 1 || links[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	p := preflightPlace{codex: codex, dial: preflightDial(nil), limit: preflightTime}
	began := time.Now()
	if got := p.check(context.Background()); !maps.Equal(got, map[string]bool{"auth": false, "model": false, "runtime": true}) {
		t.Errorf("%v", got)
	}
	t.Logf("took %v", time.Since(began))
}
