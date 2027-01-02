package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"io/fs"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// netDaemon has a home, and a directory with one CA certificate.
func netDaemon(t *testing.T) (*daemon, []string, tls.Certificate) {
	t.Helper()
	d := &daemon{}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	certs := scratch(t)
	leaf, authority := testAuthority(t)
	if err := os.WriteFile(filepath.Join(certs, "0.0"), authority, 0o600); err != nil {
		t.Fatal(err)
	}
	return d, []string{certs}, leaf
}

func noDial(context.Context, string) (net.Conn, error) { return nil, errLogin }

func dotEnv(d *daemon) string {
	b, _ := os.ReadFile(filepath.Join(d.home, ".codex/.env"))
	return string(b)
}

// proxyOf returns the relay's URL from .env.
func proxyOf(t *testing.T, d *daemon) *url.URL {
	t.Helper()
	_, rest, _ := strings.Cut(dotEnv(d), "\nHTTPS_PROXY='")
	raw, _, ok := strings.Cut(rest, "'")
	u, err := url.Parse(raw)
	if !ok || err != nil || u.Hostname() != "127.0.0.1" {
		t.Fatal("no relay in .env")
	}
	return u
}

func TestNetworkKeepsPrivateState(t *testing.T) {
	d, certs, _ := netDaemon(t)
	env := filepath.Join(d.home, ".codex/.env")
	os.Mkdir(filepath.Dir(env), 0o700)
	const mine = "# mine\nHTTPS_PROXY=http://elsewhere\nKEY='a # jesusd b'\nLAST=1"
	os.WriteFile(env, []byte(mine), 0o600)
	auth := filepath.Join(d.home, ".codex/auth.json")
	os.WriteFile(auth, []byte(fakeSecret), 0o600)

	var before string
	for range 2 { // a restart replaces the lines
		ctx, cancel := context.WithCancel(context.Background())
		if err := d.openNetwork(ctx, certs, noDial); err != nil {
			t.Fatal(err)
		}
		got := dotEnv(d)
		if !strings.HasPrefix(got, mine+"\n") || strings.Count(got, envMark+"\n") != 5 || got == before {
			t.Error("wrong .env")
		}
		before = got
		if st, _ := os.Lstat(env); st.Mode() != 0o600 {
			t.Error(st.Mode())
		}
		u := proxyOf(t, d)
		cancel()
		time.Sleep(50 * time.Millisecond)
		if c, err := net.Dial("tcp4", u.Host); err == nil {
			c.Close()
			t.Error("the relay outlived its context")
		}
	}
	// Without certificates the old address must go, and everything else must stay.
	if d.openNetwork(context.Background(), []string{"/nonexistent"}, noDial) == nil {
		t.Error("no certificates, no error")
	}
	if got := dotEnv(d); got != mine+"\n" {
		t.Errorf("%q", got)
	}
	if b, _ := os.ReadFile(auth); string(b) != fakeSecret {
		t.Error("touched the sign-in")
	}
}

func TestNetworkRefusesStrangeFiles(t *testing.T) {
	d, certs, _ := netDaemon(t)
	other := filepath.Join(scratch(t), "other")
	os.WriteFile(other, []byte("x"), 0o600)
	os.Mkdir(filepath.Join(d.home, ".codex"), 0o700)
	os.Symlink(other, filepath.Join(d.home, ".codex/.env"))
	if d.openNetwork(context.Background(), certs, noDial) == nil {
		t.Error("followed a link")
	}
	if b, _ := os.ReadFile(other); string(b) != "x" {
		t.Error("changed the target")
	}
	d, certs, _ = netDaemon(t)
	os.Mkdir(filepath.Join(d.home, ".codex"), 0o755)
	os.Chmod(filepath.Join(d.home, ".codex"), 0o755)
	if d.openNetwork(context.Background(), certs, noDial) == nil {
		t.Error("used a shared directory")
	}
}

func TestNetworkReachesOnlyOpenAI(t *testing.T) {
	d, certs, leaf := netDaemon(t)
	up, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{leaf}})
	if err != nil {
		t.Fatal(err)
	}
	defer up.Close()
	go http.Serve(up, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, r.Host) }))
	var mu sync.Mutex
	var dialed []string
	err = d.openNetwork(t.Context(), certs, func(_ context.Context, host string) (net.Conn, error) {
		mu.Lock()
		dialed = append(dialed, host)
		mu.Unlock()
		return net.Dial("tcp4", up.Addr().String())
	})
	if err != nil {
		t.Fatal(err)
	}
	u := proxyOf(t, d)
	connect := func(target string, user *url.Userinfo) int {
		c, err := net.Dial("tcp4", u.Host)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(5 * time.Second))
		r := &http.Request{Method: "CONNECT", URL: &url.URL{Opaque: target}, Host: target, Header: http.Header{}}
		if user != nil {
			password, _ := user.Password()
			basic := &http.Request{Header: http.Header{}}
			basic.SetBasicAuth(user.Username(), password)
			r.Header.Set("Proxy-Authorization", basic.Header.Get("Authorization"))
		}
		r.Write(c)
		a, err := http.ReadResponse(bufio.NewReader(c), r)
		if err != nil {
			t.Fatal(err)
		}
		return a.StatusCode
	}
	for target, want := range map[string]int{"auth.openai.com:443": 200, "chatgpt.com:443": 200, "chatgpt.com:80": 403,
		"ab.chatgpt.com:443": 403, "api.openai.com:443": 403, "github.com:443": 403, "127.0.0.1:443": 403,
		"chatgpt.com.evil.example:443": 403} {
		if got := connect(target, u.User); got != want {
			t.Errorf("%s: %d", target, got)
		}
	}
	if connect("chatgpt.com:443", nil) != 403 || connect("chatgpt.com:443", url.UserPassword("jesusd", "x")) != 403 {
		t.Error("no password needed")
	}
	mu.Lock()
	defer mu.Unlock()
	slices.Sort(dialed)
	if !slices.Equal(dialed, []string{"auth.openai.com", "chatgpt.com"}) {
		t.Error(dialed)
	}
}

// T3 and the bridge must not see the password, and T3 must start without a network.
func TestT3NeverSeesTheProxy(t *testing.T) {
	for _, working := range []bool{true, false} {
		d, certs, _ := netDaemon(t)
		if !working {
			certs = nil
		}
		if err := d.openNetwork(t.Context(), certs, noDial); (err == nil) != working {
			t.Fatal(err)
		}
		d.t3 = script(t, `/usr/bin/env > "$HOME/env"; /bin/cat >> "$HOME/env"; echo "$@" >> "$HOME/env"`)
		d.bridge = script(t, `/usr/bin/env > "$HOME/bridge"; /bin/cat >> "$HOME/bridge"`)
		if err := d.start(); err != nil {
			t.Fatal(err)
		}
		<-d.exited
		d.call(context.Background(), "list", []byte("{}\n"))
		for _, name := range []string{"env", "bridge"} {
			b, _ := os.ReadFile(filepath.Join(d.home, name))
			b = append([]byte("\n"), b...) // the shell chooses the order
			if len(b) < 9 || bytes.Contains(b, []byte("jesusd:")) || bytes.Contains(b, []byte("\nHTTPS_PROXY=")) {
				t.Errorf("%s has the proxy or is empty", name)
			}
			if has := bytes.Contains(b, []byte("\n"+codexArgs()+"\n")); has != (name == "env") {
				t.Errorf("%s: arguments for Codex: %t", name, has)
			}
		}
	}
}

// TestCodexRegistersPhoneServers asks the pinned Codex what it makes of the arguments for
// T3. Approval without a prompt must stay limited to the two built-in phone servers.
func TestCodexRegistersPhoneServers(t *testing.T) {
	codex := loopbackOnly(t, "JESUSD_CODEX")
	home := t.TempDir()
	if err := os.Mkdir(filepath.Join(home, ".codex"), 0o700); err != nil {
		t.Fatal(err)
	}
	_, args, _ := strings.Cut(codexArgs(), "=")
	cmd := exec.Command("/bin/sh", "-c", "exec "+codex+" "+args+" mcp list --json")
	cmd.Dir, cmd.Env = home, []string{"HOME=" + home, "PATH=/usr/bin:/bin", "TMPDIR=" + home}
	out, err := cmd.Output()
	if err != nil {
		t.Fatal(err)
	}
	var servers []struct {
		Name      string
		Enabled   bool
		Timeout   float64 `json:"tool_timeout_sec"`
		Transport struct {
			Command string
			Args    []string
			EnvVars []any `json:"env_vars"`
		}
	}
	if err := json.Unmarshal(out, &servers); err != nil {
		t.Fatalf("%v: %s", err, out)
	}
	var got []string
	for _, s := range servers {
		got = append(got, fmt.Sprint(s.Name, s.Enabled, s.Timeout, s.Transport.Command, s.Transport.Args, s.Transport.EnvVars))
	}
	want := []string{
		fmt.Sprint("device", true, 150.0, "/product/bin/jos/phone-mcp", []string{"--android", "--actions"}, []any{"CODEX_HOME"}),
		fmt.Sprint("phone", true, 55.0, "/product/bin/jos/phone-mcp", []string{"--android", "--interactive"}, []any{"CODEX_HOME"}),
		fmt.Sprint("system", true, 15.0, "/product/bin/jos/phone-mcp", []string{"--android", "--system"}, []any{}),
	}
	if !slices.Equal(got, want) {
		t.Errorf("servers: %q", got)
	}
}

// loopbackOnly returns the program in variable name, or skips.
func loopbackOnly(t *testing.T, name string) string {
	t.Helper()
	path := os.Getenv(name)
	if path == "" {
		t.Skip(name + " is not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 || ifs[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	return path
}

// leaked lists the files below dir that contain the password, other than .env.
func leaked(dir, password string) (found []string) {
	filepath.WalkDir(dir, func(path string, e fs.DirEntry, err error) error {
		if err == nil && e.Type().IsRegular() && path != filepath.Join(dir, ".codex/.env") {
			if b, _ := os.ReadFile(path); bytes.Contains(b, []byte(password)) {
				found = append(found, path)
			}
		}
		return nil
	})
	return found
}

// TestT3RealServer lets the real T3 start the real Codex, which reaches a scripted OpenAI
// through .env alone. It needs JESUSD_T3, JESUSD_BRIDGE and JESUSD_CODEX. No account is used.
func TestT3RealServer(t *testing.T) {
	t3, bridge, codex := loopbackOnly(t, "JESUSD_T3"), loopbackOnly(t, "JESUSD_BRIDGE"), loopbackOnly(t, "JESUSD_CODEX")
	for _, mode := range []string{"online", "hanging", "none"} {
		t.Run(mode, func(t *testing.T) {
			d, certs, leaf := netDaemon(t)
			d.t3, d.bridge = t3, bridge
			ran := filepath.Join(d.home, "ran")
			wrapper := script(t, `{ echo "ARGS $*"; /usr/bin/env; } >> `+ran+`; exec `+codex+` "$@"`)
			settings, _ := json.Marshal(map[string]any{"enableProviderUpdateChecks": false,
				"providers": map[string]any{"codex": map[string]any{"binaryPath": wrapper}}})
			if err := os.WriteFile(filepath.Join(d.base, "userdata/settings.json"), settings, 0o600); err != nil {
				t.Fatal(err)
			}
			up, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{leaf}})
			if err != nil {
				t.Fatal(err)
			}
			defer up.Close()
			served := make(chan string, 999)
			go http.Serve(up, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				served <- r.Host + r.URL.Path
				http.NotFound(w, r)
			}))
			dial := func(ctx context.Context, host string) (net.Conn, error) {
				if mode == "hanging" {
					<-ctx.Done()
					return nil, errLogin
				}
				return net.Dial("tcp4", up.Addr().String())
			}
			if mode == "none" {
				certs = nil
			}
			if err := d.openNetwork(t.Context(), certs, dial); (err == nil) != (mode != "none") {
				t.Fatal(err)
			}
			if err := d.start(); err != nil {
				t.Fatal(err)
			}
			defer d.stop()
			at := time.Now()
			if err := d.ready(context.Background()); err != nil {
				t.Fatal(err)
			}
			t.Logf("ready after %v", time.Since(at))
			var got []byte
			for range 100 {
				if got, _ = os.ReadFile(ran); bytes.Contains(got, []byte("ARGS app-server")) {
					break
				}
				time.Sleep(200 * time.Millisecond)
			}
			var app string
			for line := range strings.Lines(string(got)) {
				if strings.HasPrefix(line, "ARGS app-server") && strings.Contains(line, "-c") {
					app = line
				}
			}
			t.Log(app)
			for _, want := range []string{" analytics.enabled=false ", ` otel.metrics_exporter="none" `,
				` shell_environment_policy.set.HTTPS_PROXY=""`, " --disable shell_snapshot "} {
				if !strings.Contains(app, want) {
					t.Errorf("T3 did not pass %q", want)
				}
			}
			if bytes.Contains(got, []byte("\nHTTPS_PROXY=")) {
				t.Error("T3 gave Codex a proxy")
			}
			if mode == "online" {
				select {
				case s := <-served:
					t.Log("Codex asked for " + s)
				case <-time.After(20 * time.Second):
					t.Error("Codex did not reach the scripted provider")
				}
			}
			if mode != "none" {
				password, _ := proxyOf(t, d).User.Password()
				if found := leaked(d.home, password); found != nil {
					t.Errorf("password in %v", found)
				}
			}
		})
	}
}

// TestT3RealCodex runs the pinned Codex as T3 does. An agent's shell must not see the
// password, and Codex must trust Android's certificates.
func TestT3RealCodex(t *testing.T) {
	codex := loopbackOnly(t, "JESUSD_CODEX")
	d, certs, leaf := netDaemon(t)
	up, err := tls.Listen("tcp4", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{leaf}})
	if err != nil {
		t.Fatal(err)
	}
	defer up.Close()
	go http.Serve(up, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/accounts/deviceauth/usercode" {
			http.NotFound(w, r)
			return
		}
		fmt.Fprintf(w, `{"device_auth_id":"x","user_code":%q,"interval":"1"}`, testCode)
	}))
	if err := d.openNetwork(t.Context(), certs, func(context.Context, string) (net.Conn, error) {
		return net.Dial("tcp4", up.Addr().String())
	}); err != nil {
		t.Fatal(err)
	}
	_, args, _ := strings.Cut(codexArgs(), "=")
	a := &account{codex: script(t, "unset HTTPS_PROXY HTTP_PROXY ALL_PROXY\nexec "+codex+` "$@" `+args), home: d.home, path: "/usr/bin:/bin"}
	c, err := a.start(context.Background(), d.tmp, "")
	if err != nil {
		t.Fatal(err)
	}
	defer c.stop(codexGrace)
	var login struct{ UserCode string }
	if err := c.call(context.Background(), "account/login/start", map[string]any{"type": "chatgptDeviceCode"}, &login); err != nil || login.UserCode != testCode {
		t.Fatalf("no network: %v", err)
	}
	var shell struct{ Stdout string }
	if err := c.call(context.Background(), "command/exec", map[string]any{"command": []string{"/usr/bin/env"}}, &shell); err != nil {
		t.Fatal(err)
	}
	password, _ := proxyOf(t, d).User.Password()
	if !strings.Contains(shell.Stdout, "HTTPS_PROXY=\n") || strings.Contains(shell.Stdout, password) {
		t.Error("the shell sees the proxy")
	}
	if found := leaked(d.home, password); found != nil {
		t.Errorf("password in %v", found)
	}
}
