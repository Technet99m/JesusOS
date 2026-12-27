package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"io"
	"jesusos.org/t3bridge/ws"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"
)

// scratch is not removed: the caller chooses TMPDIR and keeps or clears it.
func scratch(t *testing.T) string {
	t.Helper()
	dir, err := os.MkdirTemp("", "t3bridge-test-")
	if err != nil {
		t.Fatal(err)
	}
	return dir
}

func TestReadRequest(t *testing.T) {
	good := map[string]request{
		`{"operation":"list","threadId":"","title":""}`:            {Operation: "list"},
		`{"operation":"new","title":" a\n\u202e b\u0000 "}` + "\n": {Operation: "new", Title: "a b"},
		`{"operation":"open","threadId":"thread:project:1-2"}`:     {Operation: "open", ThreadID: "thread:project:1-2"},
	}
	for in, want := range good {
		if got, err := readRequest(strings.NewReader(in)); err != nil || got != want {
			t.Errorf("%s: %+v %v", in, got, err)
		}
	}
	for _, in := range []string{``, `[]`, `{}`, `{"operation":"send"}`, `{"operation":"list"} {}`,
		`{"operation":"list","x":1}`, `{"operation":"open"}`, `{"operation":"open","threadId":"../x"}`,
		`{"operation":"open","threadId":"a/b"}`, `{"operation":"open","threadId":"-x"}`,
		`{"operation":"new","title":"` + strings.Repeat("x", maxTitle+1) + `"}`,
		`{"operation":"list","title":"` + strings.Repeat("x", maxRequest) + `"}`,
		"{\"operation\":\"new\",\"title\":\"\xff\"}"} {
		if _, err := readRequest(strings.NewReader(in)); err != errRequest {
			t.Errorf("accepted %.60q: %v", in, err)
		}
	}
}

func TestLoadConfig(t *testing.T) {
	dir := scratch(t)
	env := map[string]string{"T3_BIN": "/bin/true", "T3_BASE_DIR": dir + "/base", "HOME": dir + "/home",
		"T3_WORK": dir + "/work", "T3_PORT": "37911", "T3_READINESS_SECRET": strings.Repeat("a1", 32)}
	for _, k := range []string{"T3_BASE_DIR", "HOME", "T3_WORK"} {
		if err := os.Mkdir(env[k], 0o700); err != nil {
			t.Fatal(err)
		}
	}
	load := func(k, v string) error {
		_, err := loadConfig(func(name string) string {
			if name == k {
				return v
			}
			return env[name]
		})
		return err
	}
	if err := load("", ""); err != nil {
		t.Fatal(err)
	}
	os.Symlink(env["T3_WORK"], dir+"/link")
	os.Mkdir(dir+"/open", 0o700)
	os.Chmod(dir+"/open", 0o777)
	for _, c := range [][2]string{{"T3_PORT", "80"}, {"T3_PORT", "x"}, {"T3_READINESS_SECRET", ""}, {"T3_READINESS_SECRET", "short"}, {"T3_BIN", "t3"}, {"T3_BIN", dir},
		{"T3_BASE_DIR", ""}, {"T3_BASE_DIR", env["HOME"]}, {"T3_WORK", dir + "/link"},
		{"T3_WORK", dir + "/open"}, {"T3_WORK", dir + "/work/"}, {"HOME", dir + "/none"}} {
		if load(c[0], c[1]) != errConfig {
			t.Errorf("accepted %v", c)
		}
	}
}

func TestChildEnv(t *testing.T) {
	for bin, want := range map[string]bool{"/product/bin/jos/t3": true, "/product/bin/jos/t3x": false, "/opt/t3": false} {
		env := strings.Join(config{bin: bin, secret: "PRIVATE"}.childEnv(), "\n")
		if strings.Contains(env, "LD_LIBRARY_PATH=/product/bin/jos") != want || strings.Contains(env, "PRIVATE") {
			t.Errorf("%s: %s", bin, env)
		}
	}
}

func TestRPCResult(t *testing.T) {
	for in, want := range map[string]struct {
		done bool
		err  error
	}{
		`{"_tag":"Exit","requestId":"1","exit":{"_tag":"Success","value":{"sequence":3}}}`:   {true, nil},
		`[{"_tag":"Pong"},{"_tag":"Exit","requestId":"1","exit":{"_tag":"Success"}}]`:        {true, nil},
		`{"_tag":"Exit","requestId":"1","exit":{"_tag":"Failure","cause":[{"error":"no"}]}}`: {true, errThread},
		`{"_tag":"Exit","requestId":"2","exit":{"_tag":"Success"}}`:                          {false, nil},
		`{"_tag":"Defect","defect":"x"}`:                                                     {true, errThread},
		`{"_tag":"Exit","requestId":"1"}`:                                                    {true, errThread},
		`nonsense`:                                                                           {false, errThread},
	} {
		if done, err := rpcResult([]byte(in)); done != want.done || err != want.err {
			t.Errorf("%s: %v %v", in, done, err)
		}
	}
}

func TestSocketFrames(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	s := ws.New(a, 1<<20)
	pong := make(chan []byte, 1)
	go func() {
		b.Write([]byte{0x01, 2, 'h', 'e'}) // fragment
		b.Write([]byte{0x89, 1, 'p'})      // ping between fragments
		p := make([]byte, 7)
		io.ReadFull(b, p)
		pong <- p
		b.Write([]byte{0x80, 1, 'y'})
		long := binary.BigEndian.AppendUint16([]byte{0x81, 126}, 300)
		b.Write(append(long, bytes.Repeat([]byte("z"), 300)...))
		b.Write([]byte{0x81, 0x81, 0, 0, 0, 0, 'm'}) // servers must not mask
	}()
	if m, err := s.Read(); err != nil || string(m) != "hey" {
		t.Fatalf("%q %v", m, err)
	}
	if p := <-pong; p[0] != 0x8a || p[1] != 0x81 || p[6]^p[2] != 'p' {
		t.Fatalf("pong %x", p)
	}
	if m, err := s.Read(); err != nil || len(m) != 300 {
		t.Fatalf("%d %v", len(m), err)
	}
	if _, err := s.Read(); err == nil {
		t.Fatal("accepted a masked frame")
	}
}

func TestProjectThreadsAndNewest(t *testing.T) {
	var sh shell
	json.Unmarshal([]byte(`{"threads":[
		{"id":"old","projectId":"p","title":"Old","updatedAt":"2026-01-01T00:00:00.000Z"},
		{"id":"new","projectId":"p","title":"New\n\u202ex","updatedAt":"2026-01-02T00:00:00.000Z"},
		{"id":"other","projectId":"q","title":"Other","updatedAt":"2026-01-03T00:00:00.000Z"},
		{"id":"gone","projectId":"p","updatedAt":"2026-01-03T00:00:00.000Z","deletedAt":"2026-01-03T00:00:00.000Z"},
		{"id":"sub","projectId":"p","updatedAt":"2026-01-03T00:00:00.000Z","lineage":{"relationshipToParent":"subagent"}}]}`), &sh)
	got := projectThreads(&sh, "p")
	if len(got) != 2 || got[0] != (thread{"new", "New x"}) || got[1].ID != "old" {
		t.Fatalf("%+v", got)
	}
	var all []message
	for i := range 300 {
		all = append(all, message{"user", strconv.Itoa(i)})
	}
	if n := newest(all); len(n) != maxMessages || n[len(n)-1].Text != "299" {
		t.Fatalf("%d", len(n))
	}
	if n := newest([]message{{"user", strings.Repeat("é", maxText)}}); len(n) != 1 || len(n[0].Text) > maxMessage+3 {
		t.Fatal("long message not shortened")
	}
}

// The rest runs the built bridge against the real T3 0.1.18, and needs
//
//	T3BRIDGE_T3=/path/to/t3 T3BRIDGE_BIN=/path/to/t3bridge
//
// Run it in a network namespace with only loopback. See README.md.
type rig struct {
	t                     *testing.T
	t3, bridge, dir       string
	base, home, tmp, work string
	port                  int
	secret                string
	server                *exec.Cmd
}

func newRig(t *testing.T) *rig {
	r := &rig{t: t, t3: os.Getenv("T3BRIDGE_T3"), bridge: os.Getenv("T3BRIDGE_BIN")}
	if r.t3 == "" || r.bridge == "" {
		t.Skip("T3BRIDGE_T3 and T3BRIDGE_BIN are not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	r.dir, r.secret = scratch(t), secret()
	for p, name := range map[*string]string{&r.base: "base", &r.home: "home", &r.tmp: "tmp", &r.work: "work"} {
		*p = filepath.Join(r.dir, name)
		if err := os.Mkdir(*p, 0o700); err != nil {
			t.Fatal(err)
		}
	}
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	r.port = l.Addr().(*net.TCPAddr).Port
	l.Close()
	return r
}

func (r *rig) env() []string {
	return []string{"HOME=" + r.home, "TMPDIR=" + r.tmp, "PATH=/usr/bin:/bin",
		"T3CODE_TELEMETRY_ENABLED=false", "DO_NOT_TRACK=1", "T3_BIN=" + r.t3, "T3_BASE_DIR=" + r.base,
		"T3_WORK=" + r.work, "T3_PORT=" + strconv.Itoa(r.port), "T3_READINESS_SECRET=" + r.secret}
}

func secret() string {
	b := make([]byte, 32)
	rand.Read(b)
	return hex.EncodeToString(b)
}

// launch is the contract in README.md.
func (r *rig) launch() {
	r.t.Helper()
	r.secret = secret()
	unused := secret()
	r.server = exec.Command(r.t3, "serve", "--mode", "web", "--host", "127.0.0.1", "--port", strconv.Itoa(r.port),
		"--base-dir", r.base, "--no-browser", "--bootstrap-fd", "0")
	r.server.Env = []string{"HOME=" + r.home, "TMPDIR=" + r.tmp, "PATH=/usr/bin:/bin",
		"T3CODE_TELEMETRY_ENABLED=false", "DO_NOT_TRACK=1"}
	r.server.Dir = r.work
	boot, _ := json.Marshal(map[string]any{"mode": "desktop", "noBrowser": true, "port": r.port,
		"host": "127.0.0.1", "desktopBootstrapToken": unused, "desktopBootstrapSecret": unused,
		"desktopReadinessSecret": r.secret, "tailscaleServeEnabled": false, "tailscaleServePort": 443})
	r.server.Stdin = bytes.NewReader(append(boot, '\n'))
	if err := r.server.Start(); err != nil {
		r.t.Fatal(err)
	}
}

func (r *rig) start() {
	r.t.Helper()
	r.launch()
	for range 300 {
		if out, _ := r.call(`{"operation":"list"}`); !bytes.Contains(out, []byte(`"server_unavailable"`)) {
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	r.t.Fatal("server not ready")
}

func (r *rig) stop(sig syscall.Signal) {
	r.server.Process.Signal(sig)
	r.server.Wait()
}

func (r *rig) call(in string) ([]byte, error) {
	cmd := exec.Command(r.bridge)
	cmd.Env, cmd.Stdin = r.env(), strings.NewReader(in)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	out, err := cmd.Output()
	if stderr.Len() != 0 {
		r.t.Errorf("stderr: %d bytes", stderr.Len())
	}
	if bytes.Count(out, []byte("\n")) != 1 {
		r.t.Errorf("not one line: %q", out)
	}
	return out, err
}

func (r *rig) ok(in string) response {
	r.t.Helper()
	out, err := r.call(in)
	var res response
	if err != nil || json.Unmarshal(out, &res) != nil {
		r.t.Fatalf("%s: %s %v", in, out, err)
	}
	return res
}

func (r *rig) fails(in string, want ...code) {
	r.t.Helper()
	out, err := r.call(in)
	for _, c := range want {
		if err != nil && string(out) == `{"error":"`+string(c)+`"}`+"\n" {
			return
		}
	}
	r.t.Errorf("%s: got %s, want %v", in, out, want)
}

func (r *rig) cli(args ...string) []byte {
	r.t.Helper()
	cmd := exec.Command(r.t3, args...)
	cmd.Env, cmd.Dir = r.env(), r.work
	out, err := cmd.Output()
	if err != nil {
		r.t.Fatalf("t3 %s failed", args[0])
	}
	return out
}

func TestRealServer(t *testing.T) {
	r := newRig(t)
	r.fails(`{"operation":"list"}`, errUnavailable)
	r.start()
	defer func() { r.stop(syscall.SIGTERM) }()

	begin := time.Now()
	if res := r.ok(`{"operation":"list"}`); res.Project != projectTitle || res.Threads == nil || len(res.Threads) != 0 {
		t.Fatalf("%+v", res)
	}
	t.Logf("list took %v", time.Since(begin))
	begin = time.Now()
	made := r.ok(`{"operation":"new","threadId":"","title":"Groceries <&> ✓"}`)
	t.Logf("new took %v", time.Since(begin))
	if len(made.Threads) != 1 || made.Selected != made.Threads[0].ID || made.Threads[0].Title != "Groceries <&> ✓" ||
		made.Messages == nil || len(*made.Messages) != 0 {
		t.Fatalf("%+v", made)
	}
	untitled := r.ok(`{"operation":"new"}`)
	if untitled.Threads[0].Title != defaultTitle || untitled.Threads[0].ID != untitled.Selected {
		t.Fatalf("%+v", untitled)
	}
	open := `{"operation":"open","threadId":"` + made.Selected + `"}`
	if got := r.ok(open); got.Selected != made.Selected || got.Messages == nil || len(*got.Messages) != 0 {
		t.Fatalf("%+v", got)
	}
	r.fails(`{"operation":"open","threadId":"missing"}`, errNotFound)

	// T3's own CLI sees the threads, and no run ever started.
	var listed []struct {
		ID     string `json:"threadId"`
		Status string `json:"status"`
	}
	list := r.cli("thread", "list", "--base-dir", r.base, "--project", r.work, "--json")
	if json.Unmarshal(list, &listed) != nil || len(listed) != 2 || listed[0].Status != "idle" || listed[1].Status != "idle" {
		t.Fatalf("t3 thread list: %+v", listed)
	}

	// A thread of another project is neither listed nor opened.
	other := filepath.Join(r.dir, "other")
	os.Mkdir(other, 0o700)
	r.cli("project", "add", "--base-dir", r.base, other)
	// There is no provider on PATH and no network, so this message stays unanswered.
	start := func(dir string) string {
		var s struct {
			ID string `json:"threadId"`
		}
		json.Unmarshal(r.cli("thread", "start", "--base-dir", r.base, "--provider", "codex",
			"--model", "none", "--title", "Fixture", "--json", dir, "fixture text"), &s)
		return s.ID
	}
	r.fails(`{"operation":"open","threadId":"`+start(other)+`"}`, errNotFound)
	seeded := r.ok(`{"operation":"open","threadId":"` + start(r.work) + `"}`)
	if len(seeded.Threads) != 3 || len(*seeded.Messages) != 1 || (*seeded.Messages)[0] != (message{"user", "fixture text"}) {
		t.Fatalf("%+v", seeded)
	}

	// Threads survive a server restart.
	r.stop(syscall.SIGTERM)
	r.fails(open, errUnavailable)
	r.start()
	if got := r.ok(open); got.Selected != made.Selected || len(got.Threads) != 3 {
		t.Fatalf("%+v", got)
	}
	filepath.WalkDir(r.dir, func(p string, d os.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() {
			if b, _ := os.ReadFile(p); bytes.Contains(b, []byte(r.secret)) {
				t.Errorf("readiness secret in %s", d.Name())
			}
		}
		return nil
	})
	if left := r.cli("auth", "session", "list", "--base-dir", r.base, "--json"); bytes.Contains(left, []byte("JesusOS")) {
		t.Error("a bridge session was not revoked")
	}
}

func TestConcurrentFirstUse(t *testing.T) {
	r := newRig(t)
	r.launch()
	defer r.stop(syscall.SIGTERM)
	var wg sync.WaitGroup
	for range 3 {
		wg.Go(func() {
			for range 100 {
				if out, err := r.call(`{"operation":"new"}`); err == nil {
					return
				} else if !bytes.Contains(out, []byte("server_unavailable")) {
					t.Errorf("%s", out)
					return
				}
				time.Sleep(200 * time.Millisecond)
			}
			t.Error("never ready")
		})
	}
	wg.Wait()
	if res := r.ok(`{"operation":"list"}`); len(res.Threads) != 3 {
		t.Fatalf("threads split across projects: %+v", res)
	}
}

// spoof is another app on T3's port. It answers like T3, keeps what it is sent, and
// answers the challenge with whatever proof returns.
func spoof(t *testing.T, port int, proof func(challenge string) string) (func() string, func()) {
	l, err := net.Listen("tcp4", "127.0.0.1:"+strconv.Itoa(port))
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var seen bytes.Buffer
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, q *http.Request) {
		mu.Lock()
		q.Write(&seen)
		mu.Unlock()
		if c := q.URL.Query().Get("challenge"); c != "" {
			io.WriteString(w, proof(c))
			return
		}
		io.WriteString(w, `{"serverVersion":"0.1.18","projects":[],"threads":[]}`)
	})}
	go srv.Serve(l)
	return func() string { mu.Lock(); defer mu.Unlock(); return seen.String() }, func() { srv.Close() }
}

func hexMAC(key, msg string) string {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(msg))
	return hex.EncodeToString(m.Sum(nil))
}

func TestSpoofGetsOnlyAChallenge(t *testing.T) {
	l, _ := net.Listen("tcp4", "127.0.0.1:0")
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()
	cfg := config{secret: secret(), port: port}
	replayed := hexMAC(cfg.secret, "t3-desktop-readiness:"+strings.Repeat("0", 64))
	for name, proof := range map[string]func(string) string{
		"empty":     func(string) string { return "" },
		"echo":      func(c string) string { return c },
		"other key": func(c string) string { return hexMAC(secret(), "t3-desktop-readiness:"+c) },
		"replay":    func(string) string { return replayed },
	} {
		seen, stop := spoof(t, port, proof)
		a := &api{cfg: cfg, http: client(cfg), token: "PRIVATE"}
		if _, err := a.shell(context.Background()); err != errUntrusted {
			t.Errorf("%s: %v", name, err)
		}
		if err := a.call(context.Background(), "x", "PRIVATE"); err != errUntrusted {
			t.Errorf("%s over WebSocket: %v", name, err)
		}
		stop()
		if s := seen(); strings.Contains(s, "PRIVATE") || strings.Contains(s, cfg.secret) || strings.Count(s, "GET ") != 2 {
			t.Errorf("%s: spoof saw more than two challenges", name)
		}
	}
	// The right proof is accepted, so the refusals above are about the proof.
	_, stop := spoof(t, port, func(c string) string { return hexMAC(cfg.secret, "t3-desktop-readiness:"+c) })
	defer stop()
	a := &api{cfg: cfg, http: client(cfg)}
	if _, err := a.shell(context.Background()); err != nil {
		t.Error(err)
	}
}

func TestSpoofedAndForeignServer(t *testing.T) {
	r := newRig(t)
	r.start()
	good := r.secret
	r.secret = secret() // the genuine program, but not the instance our parent started
	r.fails(`{"operation":"list"}`, errUntrusted)
	r.secret = good
	r.ok(`{"operation":"list"}`)

	// The server crashes and leaves its state behind, and its port is taken.
	r.stop(syscall.SIGKILL)
	seen, stop := spoof(t, r.port, func(c string) string { return c })
	defer stop()
	r.fails(`{"operation":"new"}`, errUntrusted)
	if s := seen(); strings.Count(s, "HTTP/1.1") != 1 || strings.Contains(s, "Authorization") {
		t.Error("spoof saw more than one challenge")
	}
}
