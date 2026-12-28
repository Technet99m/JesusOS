package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strings"
	"testing"
	"time"
)

func TestWebRequestIsExact(t *testing.T) {
	if op, _, ok := readRequest(strings.NewReader(`{"operation":"web"}` + "\n")); !ok || op != "web" {
		t.Error("refused")
	}
	for _, in := range []string{`{"operation":"web","title":"x"}`, `{"operation":"web","threadId":"x"}`, `{"operation": "web"}`} {
		if _, _, ok := readRequest(strings.NewReader(in + "\n")); ok {
			t.Errorf("accepted %s", in)
		}
	}
}

// An app that took T3's port must never see T3's session.
func TestImpostorGetsNoCredential(t *testing.T) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	seen := make(chan string, 1)
	go func() {
		c, err := l.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		req, _ := http.ReadRequest(bufio.NewReader(c))
		io.WriteString(c, "HTTP/1.1 200 OK\r\nContent-Length: 64\r\n\r\n"+strings.Repeat("0", 64))
		rest, _ := io.ReadAll(c)
		seen <- fmt.Sprint(req.URL.Path, req.Header, string(rest))
	}()
	d := &daemon{base: scratch(t), port: l.Addr().(*net.TCPAddr).Port, secret: secret()}
	w, err := d.startWeb()
	if err != nil {
		t.Fatal(err)
	}
	defer w.server.Close()
	w.token = fakeSecret
	if _, ok := w.get(context.Background(), "/"); ok {
		t.Error("trusted an impostor")
	}
	if got := <-seen; got != "/.well-known/t3/desktop-readinessmap[]" {
		t.Errorf("sent %q", got)
	}
}

// pinned is a client that behaves as the WebView must.
func pinned(sum string) *http.Client {
	return &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{
		InsecureSkipVerify: true,
		VerifyConnection: func(s tls.ConnectionState) error {
			if h := sha256.Sum256(s.PeerCertificates[0].Raw); hex.EncodeToString(h[:]) != sum {
				return errors.New("wrong certificate")
			}
			return nil
		}}}}
}

// TestRealWeb needs what TestRealServer needs, with client beside JESUSD_T3.
func TestRealWeb(t *testing.T) {
	d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
	if d.t3 == "" || d.bridge == "" {
		t.Skip("JESUSD_T3 and JESUSD_BRIDGE are not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	defer d.stop()
	if err := d.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
	w, err := d.startWeb()
	if err != nil {
		t.Fatal(err)
	}
	dial := listen(t, newService(anyone, d.operations(w)))
	ask := func() string {
		c := dial()
		io.WriteString(c, `{"operation":"web"}`+"\n")
		return answer(c)
	}
	begin := time.Now()
	line := ask()
	t.Logf("web took %v", time.Since(begin))
	var r struct{ URL, Cookie, CertificateSha256 string }
	if json.Unmarshal([]byte(line), &r) != nil || r.URL == "" || r.Cookie == "" {
		t.Fatal("no session")
	}
	token := w.token
	if token == "" || strings.Contains(line, token) || strings.Contains(r.URL, w.cookie) {
		t.Error("credential in the wrong place")
	}
	if ask() != line || w.token != token {
		t.Error("a second request changed the session")
	}

	client := pinned(r.CertificateSha256)
	cookie, _, _ := strings.Cut(r.Cookie, ";")
	origin := strings.TrimSuffix(r.URL, "/")
	do := func(method, path string, head map[string]string) (*http.Response, string) {
		t.Helper()
		req, _ := http.NewRequest(method, origin+path, nil)
		for k, v := range head {
			if k == "Host" {
				req.Host = v
			}
			req.Header.Set(k, v)
		}
		resp, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		if strings.Contains(string(b)+fmt.Sprint(resp.Header), token) || resp.Header.Get("Set-Cookie") != "" {
			t.Errorf("%s shows T3's session", path)
		}
		return resp, string(b)
	}
	ours := map[string]string{"Cookie": cookie}
	page, html := do("GET", "/", ours)
	if page.StatusCode != 200 || !strings.Contains(html, `id="root"`) {
		t.Fatalf("page: %d", page.StatusCode)
	}
	script := regexp.MustCompile(`src="(/assets/[^"]+\.js)"`).FindStringSubmatch(html)
	if script == nil {
		t.Fatal("no script in the page")
	}
	if s, js := do("GET", script[1], ours); s.StatusCode != 200 || len(js) < 1000 || !strings.Contains(s.Header.Get("Content-Type"), "javascript") {
		t.Errorf("script: %d, %d bytes", s.StatusCode, len(js))
	}
	if _, body := do("GET", "/api/auth/session", ours); !strings.Contains(body, `"authenticated":true`) {
		t.Error("the page is not signed in")
	}
	if resp, _ := do("POST", "/api/auth/websocket-ticket", map[string]string{"Cookie": cookie, "Origin": origin}); resp.StatusCode != 200 {
		t.Errorf("ticket: %d", resp.StatusCode)
	}

	for name, head := range map[string]map[string]string{
		"no cookie":      {},
		"wrong cookie":   {"Cookie": webCookie + "=" + secret()},
		"two cookies":    {"Cookie": webCookie + "=x; " + cookie},
		"foreign origin": {"Cookie": cookie, "Origin": "https://127.0.0.1:1"},
		"null origin":    {"Cookie": cookie, "Origin": "null"},
		"foreign host":   {"Cookie": cookie, "Host": "evil.example"},
		"T3's bearer":    {"Authorization": "Bearer " + token},
	} {
		if resp, body := do("GET", "/", head); resp.StatusCode != 403 || body != "" {
			t.Errorf("%s: %d", name, resp.StatusCode)
		}
	}
	if _, err := pinned(strings.Repeat("0", 64)).Get(r.URL); err == nil {
		t.Error("the pin does nothing")
	}

	// The real socket of the UI, through the gateway.
	u, _ := url.Parse(r.URL)
	upgrade := func(cookie string) string {
		c, err := tls.Dial("tcp4", u.Host, client.Transport.(*http.Transport).TLSClientConfig)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(10 * time.Second))
		fmt.Fprintf(c, "GET /ws?orchestrationProtocol=2 HTTP/1.1\r\nHost: %s\r\nOrigin: %s\r\nCookie: %s\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"+
			"Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n", u.Host, origin, cookie)
		status, _ := bufio.NewReader(c).ReadString('\n')
		return strings.TrimSpace(status)
	}
	if got := upgrade(cookie); !strings.Contains(got, " 101 ") {
		t.Errorf("websocket: %s", got)
	}
	if got := upgrade("x=y"); !strings.Contains(got, " 403 ") {
		t.Errorf("websocket without cookie: %s", got)
	}

	// A session that was revoked in T3 is replaced on the next open.
	if _, err := d.auth(context.Background(), "revoke", w.session); err != nil {
		t.Fatal(err)
	}
	// The native transport must recognize these responses before the next open.
	if got := upgrade(cookie); !strings.Contains(got, " 401 ") {
		t.Error("unexpected websocket response after revocation")
	}
	if resp, _ := do("POST", "/api/auth/websocket-ticket", map[string]string{"Cookie": cookie, "Origin": origin}); resp.StatusCode != 401 {
		t.Errorf("revoked ticket request: %d", resp.StatusCode)
	}
	resp, body := do("GET", "/api/auth/session", ours)
	if resp.StatusCode != 200 || !strings.Contains(body, `"authenticated":false`) {
		t.Error("unexpected session probe after revocation")
	}
	if ask() != line || w.token == token {
		t.Error("no new session after a revocation")
	}
	session := w.session
	w.close()
	if _, err := client.Get(r.URL); err == nil {
		t.Error("still serving after close")
	}
	if list, err := d.auth(context.Background(), "list", "--json"); err != nil || strings.Contains(string(list), session) {
		t.Error("the session outlived the gateway")
	}
}

func TestWebOriginPersistsButCredentialsRotate(t *testing.T) {
	d := &daemon{base: scratch(t)}
	first, err := d.startWeb()
	if err != nil {
		t.Fatal(err)
	}
	// Wait for ServeTLS to register its listener before testing shutdown.
	response, err := pinned(first.certificate).Get(first.origin)
	if err != nil {
		t.Fatal(err)
	}
	response.Body.Close()
	if other, err := d.startWeb(); err == nil {
		other.server.Close()
		t.Fatal("changed a busy origin")
	}
	if err := first.server.Close(); err != nil {
		t.Fatal(err)
	}
	next, err := d.startWeb()
	if err != nil {
		t.Fatal(err)
	}
	defer next.server.Close()
	if first.origin != next.origin || first.certificate == next.certificate || first.cookie == next.cookie {
		t.Fatal("unexpected restart state")
	}
	for _, address := range []string{"0.0.0.0:10001", "127.0.0.1:20000", "127.1.2.3:80", "[::1]:12222", "example.org:10200"} {
		if err := publish(d.base+"/web-address", []byte(address)); err != nil {
			t.Fatal(err)
		}
		if l, err := d.listenWeb(); err == nil {
			l.Close()
			t.Error("accepted unsafe address")
		}
	}
}
