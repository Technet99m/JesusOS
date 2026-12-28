package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"io/fs"
	"math/big"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

const (
	testCode   = "ABCD-12345"
	showsCode  = `{"url":"` + loginURL + `","code":"` + testCode + `"}` + "\n"
	succeeded  = `{"signedIn":true}` + "\n"
	notSigned  = `{"signedIn":false}` + "\n"
	fakeSecret = "do-not-repeat-this"
)

// TestLoginFakeCodex is not a test. fakeCodex runs it as the app-server.
func TestLoginFakeCodex(t *testing.T) {
	mode, ok := strings.CutPrefix(os.Args[len(os.Args)-1], "fake-codex=")
	if !ok {
		t.Skip("only runs as a child")
	}
	home := os.Getenv("CODEX_HOME")
	auth := filepath.Join(home, "auth.json")
	note := func(s string) {
		f, _ := os.OpenFile(filepath.Join(home, "calls"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
		f.WriteString(s + "\n")
		f.Close()
	}
	note("pid " + strconv.Itoa(os.Getpid()))
	if mode == "stubborn" { // survives a closed stdin
		defer time.Sleep(time.Hour)
	}
	if slices.Contains(os.Args, "status") {
		_, err := os.Stat(auth)
		switch {
		case mode == "bedrock":
			fmt.Fprintln(os.Stderr, "Logged in using Amazon Bedrock API key")
		case err != nil:
			fmt.Fprintln(os.Stderr, "Not logged in")
			os.Exit(1)
		case mode == "key":
			fmt.Fprintln(os.Stderr, "API key configured - "+fakeSecret+"\nMore")
		case mode == "slow":
			time.Sleep(time.Hour)
		default:
			fmt.Fprintln(os.Stderr, "Logged in using ChatGPT")
		}
		os.Exit(0)
	}
	in := bufio.NewScanner(os.Stdin)
	for in.Scan() {
		var m rpcMessage
		json.Unmarshal(in.Bytes(), &m)
		if m.Method != "" {
			note(m.Method)
		}
		answer := func(s string) { fmt.Printf(`{"id":%s,"result":%s}`+"\n", m.ID, s) }
		switch m.Method {
		case "initialize":
			version := codexVersion
			if mode == "version" {
				version = "0.181.0"
			}
			answer(fmt.Sprintf(`{"userAgent":"x/%s (y)","codexHome":%q}`, version, home))
		case "account/login/start":
			// A request and a notification must not be taken for the reply.
			fmt.Printf(`{"id":%s,"method":"ask","params":{}}`+"\n"+`{"method":"noise","params":{}}`+"\n", m.ID)
			link, code, kind := loginURL, testCode, "chatgptDeviceCode"
			switch mode {
			case "error":
				fmt.Printf(`{"id":%s,"error":{"code":1,"message":%q}}`+"\n", m.ID, fakeSecret)
				continue
			case "down", "flaky":
				if _, err := os.Stat(filepath.Join(home, "failed")); mode == "down" || err != nil {
					os.WriteFile(filepath.Join(home, "failed"), nil, 0o600)
					fmt.Printf(`{"id":%s,"error":{"code":1,"message":"device code request failed with status 503 %s"}}`+"\n", m.ID, fakeSecret)
					continue
				}
			case "url":
				link = "https://auth.openai.com.evil.example/codex/device"
			case "code":
				code = "ABCD-12345\\u0000" + fakeSecret
			case "kind":
				kind = "chatgpt"
			case "long":
				fmt.Println(strings.Repeat("x", maxCodexLine+1))
				continue
			}
			answer(fmt.Sprintf(`{"type":"%s","loginId":"L","verificationUrl":"%s","userCode":"%s","x":"%s"}`, kind, link, code, fakeSecret))
			fmt.Println(`{"method":"account/login/completed","params":{"loginId":"other","success":true}}`)
			switch mode {
			case "good", "flaky":
				fmt.Println("a stray line")
				os.WriteFile(auth, []byte("{}"), 0o600)
				fmt.Println(`{"method":"account/login/completed","params":{"loginId":"L","success":true}}`)
			case "unsaved":
				fmt.Println(`{"method":"account/login/completed","params":{"loginId":"L","success":true}}`)
			case "denied":
				fmt.Printf(`{"method":"account/login/completed","params":{"loginId":"L","success":false,"error":%q}}`+"\n", fakeSecret)
			case "exit":
				os.Exit(1)
			}
		}
	}
	if mode != "stubborn" {
		os.Exit(0)
	}
}

func fakeCodex(t *testing.T, mode string) *account {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	a := testAccount(t, script(t, "exec '"+exe+"' -test.run='^TestLoginFakeCodex$' -- \"$@\" 'fake-codex="+mode+"'"))
	a.dial = func(context.Context, string) (net.Conn, error) { return nil, errLogin }
	return a
}

func testAccount(t *testing.T, codex string) *account {
	certs := scratch(t)
	_, authority := testAuthority(t)
	if err := os.WriteFile(filepath.Join(certs, "0.0"), append([]byte("text\n"), authority...), 0o600); err != nil {
		t.Fatal(err)
	}
	return &account{codex: codex, home: scratch(t), path: "/nonexistent",
		certs: []string{"/nonexistent", certs}, limit: 30 * time.Second, grace: time.Second}
}

func calls(a *account) string {
	b, _ := os.ReadFile(filepath.Join(a.codexHome(), "calls"))
	return string(b)
}

// ended fails if any fake Codex of a is still alive.
func ended(t *testing.T, a *account) {
	t.Helper()
	for _, l := range strings.Split(calls(a), "\n") {
		if pid, ok := strings.CutPrefix(l, "pid "); ok {
			n, _ := strconv.Atoi(pid)
			if syscall.Kill(n, 0) != syscall.ESRCH {
				t.Errorf("Codex %d is still running", n)
			}
		}
	}
}

// startLogin returns the client's end and a channel that closes when login returns.
func startLogin(t *testing.T, ctx context.Context, a *account) (*net.UnixConn, chan struct{}) {
	t.Helper()
	pair, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	var ends [2]*net.UnixConn
	for i, fd := range pair {
		f := os.NewFile(uintptr(fd), "")
		c, err := net.FileConn(f)
		f.Close()
		if err != nil {
			t.Fatal(err)
		}
		ends[i] = c.(*net.UnixConn)
	}
	ends[0].SetDeadline(time.Now().Add(50 * time.Second))
	done := make(chan struct{})
	go func() {
		a.login(ctx, ends[1])
		ends[1].Close()
		close(done)
	}()
	t.Cleanup(func() { ends[0].Close(); <-done })
	return ends[0], done
}

func TestLoginOutcomes(t *testing.T) {
	for mode, want := range map[string]string{
		"good":    showsCode + succeeded,
		"flaky":   showsCode + succeeded,
		"down":    notSigned,
		"denied":  showsCode + notSigned,
		"unsaved": showsCode + notSigned,
		"exit":    showsCode + notSigned,
		"error":   notSigned,
		"url":     notSigned,
		"code":    notSigned,
		"kind":    notSigned,
		"long":    notSigned,
		"version": notSigned,
	} {
		a := fakeCodex(t, mode)
		told := make(chan stage, 10)
		a.note = func(s stage) { told <- s }
		c, done := startLogin(t, context.Background(), a)
		if got := answer(c); got != want {
			t.Errorf("%s: %q", mode, got)
		}
		<-done
		ended(t, a)
		why := map[string]stage{"good": "", "flaky": "", "down": "no code: provider unavailable",
			"denied": "not completed: other failure", "unsaved": "sign-in not saved", "exit": "Codex stopped",
			"error": "no code: other failure", "url": "no code: unexpected form", "code": "no code: unexpected form",
			"kind": "no code: unexpected form", "long": "no code: no answer from Codex", "version": "cannot start Codex"}[mode]
		close(told)
		if got := <-told; got != why || len(told) != 0 {
			t.Errorf("%s: told %q", mode, got)
		}
		if on := a.signedIn(context.Background()); on != (mode == "good" || mode == "flaky") {
			t.Errorf("%s: signedIn is %t", mode, on)
		}
	}
	a := testAccount(t, "/nonexistent")
	c, _ := startLogin(t, context.Background(), a)
	if got := answer(c); got != notSigned {
		t.Errorf("missing Codex: %q", got)
	}
}

// The messages are those of the real Codex 0.180.0 against a scripted provider.
func TestLoginReason(t *testing.T) {
	for message, want := range map[string]stage{
		"": "no answer from Codex",
		"error sending request for url (https://auth.openai.com/api/accounts/deviceauth/token)":           whyNetwork,
		"failed to request device code: device code request failed with status 500 Internal Server Error": whyDown,
		"device auth failed with status 502 Bad Gateway":                                                  whyDown,
		"device auth failed with status 429 Too Many Requests":                                            "provider limits requests",
		"device auth failed with status 400 Bad Request":                                                  "provider refused",
		"device auth timed out after 15 minutes":                                                          "code expired",
		"error decoding response body":                                                                    "unexpected provider reply",
		"failed to request device code: invalid type: integer `1`, expected a string at line 1 column 59": "unexpected provider reply",
		fakeSecret: "other failure",
	} {
		if got := reason(message); got != want {
			t.Errorf("%q: %q", message, got)
		}
	}
}

func TestPatientDial(t *testing.T) {
	tries := 0
	var told []stage
	a := &account{note: func(s stage) { told = append(told, s) }}
	a.dial = func(context.Context, string) (net.Conn, error) {
		if tries++; tries < 3 {
			return nil, stage("no connection")
		}
		c, _ := net.Pipe()
		return c, nil
	}
	if c, err := a.patientDial(context.Background(), "x"); err != nil || tries != 3 || len(told) != 1 {
		t.Errorf("%v after %d tries, told %q", err, tries, told)
	} else {
		c.Close()
	}
	tries = -1000
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	began := time.Now()
	if _, err := a.patientDial(ctx, "x"); err == nil || time.Since(began) > 5*time.Second {
		t.Error("outlived its context")
	}
}

func TestExplicitLoginReplacesStaleAccount(t *testing.T) {
	a := fakeCodex(t, "good")
	if _, err := a.prepare(); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(a.codexHome(), "auth.json"), []byte("{}"), 0o600); err != nil {
		t.Fatal(err)
	}
	c, _ := startLogin(t, context.Background(), a)
	if got := answer(c); got != showsCode+succeeded {
		t.Error("did not offer a fresh device code")
	}
	if !strings.Contains(calls(a), "login/start") {
		t.Error("local login status cannot verify a remote account")
	}
}

func TestSignedIn(t *testing.T) {
	for _, tt := range []struct {
		mode   string
		file   os.FileMode
		on     bool
		starts bool
	}{{"good", 0, false, false}, {"good", 0o644, false, false}, {"good", 0o600, true, true},
		{"key", 0o600, false, true}, {"bedrock", 0o600, false, true}, {"slow", 0o600, false, true}} {
		a := fakeCodex(t, tt.mode)
		if _, err := a.prepare(); err != nil {
			t.Fatal(err)
		}
		if tt.file != 0 {
			if err := os.WriteFile(filepath.Join(a.codexHome(), "auth.json"), []byte("{}"), tt.file); err != nil {
				t.Fatal(err)
			}
		}
		// The caller may use a private umask. Exercise the exact mode above.
		if tt.file != 0 {
			if err := os.Chmod(filepath.Join(a.codexHome(), "auth.json"), tt.file); err != nil {
				t.Fatal(err)
			}
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		if on := a.signedIn(ctx); on != tt.on {
			t.Errorf("%+v: %t", tt, on)
		}
		cancel()
		if starts := calls(a) != ""; starts != tt.starts {
			t.Errorf("%+v: started Codex: %t", tt, starts)
		}
		ended(t, a)
	}
}

func TestLoginStops(t *testing.T) {
	for _, how := range []string{"disconnect", "context", "timeout", "stubborn"} {
		mode := "wait"
		if how == "stubborn" {
			mode = how
		}
		a := fakeCodex(t, mode)
		if how == "timeout" {
			a.limit = 2 * time.Second
		}
		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		c, done := startLogin(t, ctx, a)
		r := bufio.NewReader(c)
		if line, _ := r.ReadString('\n'); line != showsCode {
			t.Fatalf("%s: %q", how, line)
		}
		c.CloseWrite() // a client that only stops sending stays connected
		select {
		case <-done:
			t.Fatalf("%s: gave up early", how)
		case <-time.After(600 * time.Millisecond):
		}
		switch how {
		case "context":
			cancel()
		case "disconnect", "stubborn":
			c.Close()
		}
		if how == "context" || how == "timeout" {
			if line, _ := r.ReadString('\n'); line != notSigned {
				t.Errorf("%s: %q", how, line)
			}
		}
		select {
		case <-done:
		case <-time.After(5 * time.Second):
			t.Fatalf("%s: did not stop", how)
		}
		ended(t, a)
		if !strings.Contains(calls(a), "account/login/cancel") {
			t.Errorf("%s: did not cancel", how)
		}
	}
}

// Garbage collection interrupts system calls with signals. A connected client must not look
// as if it had left.
func TestLoginClientLeft(t *testing.T) {
	pair, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	f := os.NewFile(uintptr(pair[1]), "")
	c, err := net.FileConn(f)
	f.Close()
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	client := c.(*net.UnixConn)
	stop, stopped := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(stopped)
		for {
			select {
			case <-stop:
				return
			default:
				runtime.GC()
			}
		}
	}()
	wrong := 0
	for end := time.Now().Add(2 * time.Second); time.Now().Before(end); {
		if gone(client) {
			wrong++
		}
	}
	close(stop)
	<-stopped
	if wrong != 0 {
		t.Errorf("a connected client left %d times", wrong)
	}
	syscall.Shutdown(pair[0], syscall.SHUT_WR)
	if gone(client) {
		t.Error("a client that only stopped sending left")
	}
	syscall.Close(pair[0])
	if !gone(client) {
		t.Error("a closed client did not leave")
	}
}

func TestOneLoginAtATime(t *testing.T) {
	first, second := fakeCodex(t, "wait"), fakeCodex(t, "good")
	c1, _ := startLogin(t, context.Background(), first)
	bufio.NewReader(c1).ReadString('\n')
	c2, _ := startLogin(t, context.Background(), second)
	time.Sleep(300 * time.Millisecond)
	if calls(second) != "" {
		t.Error("two logins at once")
	}
	c1.Close()
	if got := answer(c2); got != showsCode+succeeded {
		t.Errorf("%q", got)
	}
}

func TestRelay(t *testing.T) {
	up, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer up.Close()
	go func() {
		for {
			c, err := up.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(c, c); c.Close() }()
		}
	}()
	var dials atomic.Int32
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	address, err := startRelay(ctx, func(context.Context, string) (net.Conn, error) {
		dials.Add(1)
		return net.Dial("tcp4", up.Addr().String())
	})
	if err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(address)
	if err != nil {
		t.Fatal(err)
	}
	password, _ := u.User.Password()
	good := "Proxy-Authorization: Basic " + base64.StdEncoding.EncodeToString([]byte("jesusd:"+password)) + "\r\n"
	open := func(request string) (net.Conn, string) {
		c, err := net.Dial("tcp4", u.Host)
		if err != nil {
			t.Fatal(err)
		}
		c.SetDeadline(time.Now().Add(5 * time.Second))
		io.WriteString(c, request)
		b := make([]byte, 12)
		n, _ := io.ReadFull(c, b)
		return c, string(b[:n])
	}
	const ok = "CONNECT auth.openai.com:443 HTTP/1.1\r\n"
	for _, in := range []string{ok + "\r\n", ok + good[:len(good)-6] + "\r\n\r\n",
		"CONNECT example.com:443 HTTP/1.1\r\n" + good + "\r\n", "CONNECT auth.openai.com:80 HTTP/1.1\r\n" + good + "\r\n",
		"GET http://auth.openai.com/ HTTP/1.1\r\n" + good + "\r\n"} {
		if c, got := open(in); got != "HTTP/1.1 403" {
			t.Errorf("%.40q: %q", in, got)
		} else {
			c.Close()
		}
	}
	if c, got := open(ok + "X: " + strings.Repeat("x", maxProxyHead)); got != "" {
		t.Errorf("long header: %q", got)
	} else {
		c.Close()
	}
	if dials.Load() != 0 {
		t.Fatal("dialed for a refused request")
	}
	c, got := open(ok + good + "\r\n")
	defer c.Close()
	if got != "HTTP/1.1 200" {
		t.Fatalf("%q", got)
	}
	rest := make([]byte, len(" OK\r\n\r\n"))
	io.ReadFull(c, rest)
	big := bytes.Repeat([]byte("z"), 5*maxProxyHead) // more than the header limit
	go c.Write(big)
	back := make([]byte, len(big))
	if _, err := io.ReadFull(c, back); err != nil || !bytes.Equal(back, big) {
		t.Error("data changed")
	}
	cancel()
	if _, err := c.Read(back); err == nil {
		t.Error("relay outlived its context")
	}
	// Context cancellation schedules the connection and listener closes
	// independently. The EOF above can precede the listener close.
	deadline := time.Now().Add(time.Second)
	for {
		c, err := net.DialTimeout("tcp4", u.Host, 100*time.Millisecond)
		if err != nil {
			break
		}
		c.Close()
		if time.Now().After(deadline) {
			t.Fatal("still listening")
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func TestResolveAndroid(t *testing.T) {
	be := binary.BigEndian
	entry := func(address []byte, name string) []byte {
		b := be.AppendUint32(nil, 1)
		for range 4 {
			b = be.AppendUint32(b, 0)
		}
		b = append(be.AppendUint32(b, uint32(len(address))), address...)
		return append(be.AppendUint32(b, uint32(len(name))), name...)
	}
	v4 := append([]byte{2, 0, 1, 187, 192, 0, 2, 7}, make([]byte, 8)...)
	v6 := append([]byte{10, 0, 1, 187, 0, 0, 0, 0}, netip.MustParseAddr("2001:db8::7").AsSlice()...)
	v6 = append(v6, 0, 0, 0, 0)
	end := []byte{0, 0, 0, 0}
	full := bytes.Join([][]byte{[]byte("222\x00"), entry(v6, "a.example\x00"), entry(v4, ""), end}, nil)
	for i, tt := range []struct {
		reply []byte
		want  string
	}{
		{full, "[2001:db8::7 192.0.2.7]"},
		{full[:len(full)-2], "[]"},
		{append([]byte("222\x00"), end...), "[]"},
		{[]byte("401\x00\x00\x00\x00\x04\x00\x00\x00\x07"), "[]"},
		{append([]byte("222\x00"), bytes.Repeat([]byte{0xff}, 100)...), "[]"},
		{nil, "[]"},
	} {
		path := filepath.Join(scratch(t), "dns")
		l, err := net.Listen("unix", path)
		if err != nil {
			t.Fatal(err)
		}
		asked := make(chan string, 1)
		go func() {
			c, _ := l.Accept()
			q, _ := bufio.NewReader(c).ReadString(0)
			asked <- q
			c.Write(tt.reply)
			c.Close()
		}()
		got, _ := resolveAndroid(context.Background(), path, "auth.openai.com")
		if fmt.Sprint(got) != tt.want {
			t.Errorf("%d: %v", i, got)
		}
		if q := <-asked; q != "getaddrinfo auth.openai.com 443 1024 0 1 0 0\x00" {
			t.Errorf("asked %q", q)
		}
		l.Close()
	}
}

func testAuthority(t *testing.T) (tls.Certificate, []byte) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	ca := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "jesusd test"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(24 * time.Hour),
		IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	caDER, err := x509.CreateCertificate(rand.Reader, ca, ca, key.Public(), key)
	if err != nil {
		t.Fatal(err)
	}
	leaf := &x509.Certificate{SerialNumber: big.NewInt(2), Subject: pkix.Name{CommonName: "jesusd test leaf"}, DNSNames: []string{"auth.openai.com", "chatgpt.com"},
		NotBefore: ca.NotBefore, NotAfter: ca.NotAfter, KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	leafDER, err := x509.CreateCertificate(rand.Reader, leaf, ca, key.Public(), key)
	if err != nil {
		t.Fatal(err)
	}
	return tls.Certificate{Certificate: [][]byte{leafDER}, PrivateKey: key},
		pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: caDER})
}

// TestLoginRealCodex needs JESUSD_CODEX, the pinned Codex. It signs in to a scripted
// provider on loopback with made-up tokens, and refuses to run with any other network.
func TestLoginRealCodex(t *testing.T) {
	codex := os.Getenv("JESUSD_CODEX")
	if codex == "" {
		t.Skip("JESUSD_CODEX is not set")
	}
	links, err := net.Interfaces()
	if err != nil || len(links) != 1 || links[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	a := testAccount(t, codex)
	a.grace = codexGrace
	a.note = func(s stage) { t.Logf("told: %s", s) }
	leaf, authority := testAuthority(t)
	if err := os.WriteFile(filepath.Join(a.certs[1], "0.0"), authority, 0o600); err != nil {
		t.Fatal(err)
	}
	l, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{leaf}})
	if err != nil {
		t.Fatal(err)
	}
	var away atomic.Int32 // dials that still fail
	a.dial = func(context.Context, string) (net.Conn, error) {
		if away.Add(-1) >= 0 {
			return nil, stage("no connection")
		}
		return net.Dial("tcp4", l.Addr().String())
	}

	part := func(v any) string {
		b, _ := json.Marshal(v)
		return base64.RawURLEncoding.EncodeToString(b)
	}
	token := part(map[string]string{"alg": "none", "typ": "JWT"}) + "." + part(map[string]any{
		"email": fakeSecret + "@example.com", "exp": time.Now().Add(time.Hour).Unix(),
		"https://api.openai.com/auth": map[string]string{"chatgpt_plan_type": "plus",
			"chatgpt_account_id": "account-" + fakeSecret, "chatgpt_user_id": "user-" + fakeSecret}}) + ".c2ln"
	var approve, down, gap atomic.Bool
	var starts, polls atomic.Int32
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/accounts/deviceauth/usercode", func(w http.ResponseWriter, _ *http.Request) {
		starts.Add(1)
		if down.CompareAndSwap(true, false) {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		fmt.Fprintf(w, `{"device_auth_id":%q,"user_code":%q,"interval":"1"}`, fakeSecret, testCode)
	})
	mux.HandleFunc("POST /api/accounts/deviceauth/token", func(w http.ResponseWriter, _ *http.Request) {
		polls.Add(1)
		if gap.CompareAndSwap(true, false) { // lose the network between two polls
			away.Store(2)
			w.Header().Set("Connection", "close")
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if !approve.Load() {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		fmt.Fprintf(w, `{"authorization_code":%q,"code_challenge":"c","code_verifier":"v"}`, fakeSecret)
	})
	mux.HandleFunc("POST /oauth/token", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"id_token":%q,"access_token":%q,"refresh_token":%q}`, token, token, fakeSecret)
	})
	mux.HandleFunc("GET chatgpt.com/backend-api/wham/accounts/check", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"accounts":[{"id":%q,"structure":"personal","plan_type":"plus","is_deactivated":false,
			"workspace_backend_origin":"https://chatgpt.com","account_routing_override":"NO_CONSTRAINT"}],
			"default_account_id":%[1]q,"account_ordering":[%[1]q]}`, "account-"+fakeSecret)
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		t.Logf("unscripted request: %s %s%s", r.Method, r.Host, r.URL.Path)
		http.NotFound(w, r)
	})
	go http.Serve(l, mux)
	defer l.Close()

	if a.signedIn(context.Background()) {
		t.Fatal("signed in at the start")
	}
	// Leave during a login.
	c, done := startLogin(t, context.Background(), a)
	if line, _ := bufio.NewReader(c).ReadString('\n'); line != showsCode {
		t.Fatalf("%q", line)
	}
	c.Close()
	select {
	case <-done:
	case <-time.After(6 * time.Second):
		t.Fatal("did not stop")
	}
	before := polls.Load()
	time.Sleep(2500 * time.Millisecond)
	if polls.Load() != before || a.saved() {
		t.Fatal("the login went on")
	}
	// Finish one, although the provider and then the network fail for a moment.
	approve.Store(true)
	down.Store(true)
	gap.Store(true)
	c, done = startLogin(t, context.Background(), a)
	if got := answer(c); got != showsCode+succeeded {
		t.Fatalf("%q", got)
	}
	if down.Load() || gap.Load() || away.Load() >= 0 {
		t.Error("nothing failed")
	}
	<-done
	began := time.Now()
	if !a.signedIn(context.Background()) {
		t.Error("the sign-in was not kept")
	}
	t.Logf("status took %v", time.Since(began))
	c, _ = startLogin(t, context.Background(), a)
	if got := answer(c); got != showsCode+succeeded || starts.Load() != 4 {
		t.Errorf("again: %q after %d starts", got, starts.Load())
	}
	// Only auth.json may hold what the provider sent.
	filepath.WalkDir(a.home, func(path string, e fs.DirEntry, err error) error {
		if err != nil || !e.Type().IsRegular() || path == filepath.Join(a.codexHome(), "auth.json") {
			return nil
		}
		b, _ := os.ReadFile(path)
		for _, s := range []string{testCode, fakeSecret, token} {
			if bytes.Contains(b, []byte(s)) {
				t.Errorf("%s holds a secret", path)
			}
		}
		return nil
	})
}
