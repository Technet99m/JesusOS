// t3check is the in-guest, offline, headless smoke test for T3 0.1.18.
//
// It starts `t3 serve` on 127.0.0.1 with its own HOME and data directory, checks
// the server over loopback HTTP, adds, lists and removes one local project with the
// t3 CLI, and proves that stopping the server leaves no process or listener behind.
//
// It never sends a prompt or signs in. Everything t3 prints is discarded or parsed in
// memory: the report contains only fixed step names, fixed reasons and numbers.
//
// `t3 serve` always mints a five-minute startup pairing code and stores it in its own
// database, and `t3 auth pairing list` hides it, so it cannot be revoked by id. The data
// directory therefore belongs to t3check alone, and the database is deleted after the
// server stops.
//
// Build: CGO_ENABLED=0 go build -trimpath -ldflags='-s -w' -o t3check t3check.go
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const (
	wantVersion = "0.1.18"
	host        = "127.0.0.1"
	maxBody     = 1 << 20

	prSetChildSubreaper = 36
	tcpListen           = "0A"
	marker              = ".t3check"
	loopbackHex         = "0100007F" // 127.0.0.1 as /proc/net/tcp prints it on little-endian
)

type config struct {
	t3, home, base, work            string
	port                            int
	ready, command, stop, drainTime time.Duration
}

// failure carries a fixed reason. Underlying errors are never included, because they
// could quote t3 output or a response.
type failure string

func (f failure) Error() string { return string(f) }

type checker struct {
	cfg    config
	out    io.Writer
	client *http.Client
	server *exec.Cmd
	exited chan struct{}
	added  bool
	owned  bool // the data directory is ours to clean
}

func main() {
	// Pdeathsig follows the thread that started the child, so keep main on one thread.
	runtime.LockOSThread()
	cfg := config{ready: 120 * time.Second, command: 60 * time.Second,
		stop: 20 * time.Second, drainTime: 10 * time.Second}
	flag.StringVar(&cfg.t3, "t3", "/usr/local/bin/t3", "t3 binary")
	flag.StringVar(&cfg.home, "home", "/home/agent/t3-test-home", "isolated HOME")
	flag.StringVar(&cfg.base, "base-dir", "/home/agent/t3-test", "isolated T3 data directory")
	flag.StringVar(&cfg.work, "work", "/work", "existing private workspace")
	flag.IntVar(&cfg.port, "port", 37911, "loopback port")
	flag.Parse()
	if flag.NArg() != 0 {
		fmt.Println("FAIL arguments: unexpected argument")
		os.Exit(2)
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM, syscall.SIGHUP)
	defer cancel()
	if !run(ctx, cfg, os.Stdout) {
		os.Exit(1)
	}
}

func run(ctx context.Context, cfg config, out io.Writer) bool {
	c := &checker{cfg: cfg, out: out, client: loopbackClient(cfg.port)}
	steps := []struct {
		name string
		run  func(context.Context) (string, error)
	}{
		{"isolation", c.isolate},
		{"version", c.version},
		{"port-free", c.portFree},
		{"server-ready", c.start},
		{"loopback-only", c.loopbackOnly},
		{"unauthenticated", c.unauthenticated},
		{"project-add", c.projectAdd},
		{"thread-list", c.threadList},
		{"project-remove", c.projectRemove},
	}
	ok := true
	for _, s := range steps {
		if ok = c.report(s.name, func() (string, error) { return s.run(ctx) }); !ok {
			break
		}
	}
	// Always clean up, including after a failure or a signal.
	if c.added {
		cctx, cancel := context.WithTimeout(context.Background(), cfg.command)
		c.t3(cctx, "project", "remove", "--base-dir", cfg.base, cfg.work)
		cancel()
	}
	if c.server != nil && !c.report("server-stop", c.stopServer) {
		ok = false
	}
	if !c.report("no-leftovers", c.noLeftovers) {
		ok = false
	}
	if c.owned && !c.report("state-removed", func() (string, error) { return "", c.removeState() }) {
		ok = false
	}
	if ok {
		fmt.Fprintln(out, "RESULT pass")
	} else {
		fmt.Fprintln(out, "RESULT fail")
	}
	return ok
}

func (c *checker) report(name string, step func() (string, error)) bool {
	start := time.Now()
	detail, err := step()
	ms := time.Since(start).Milliseconds()
	if err != nil {
		reason := "internal error"
		var f failure
		if errors.As(err, &f) {
			reason = string(f)
		}
		fmt.Fprintf(c.out, "FAIL %s: %s (%d ms)\n", name, reason, ms)
		return false
	}
	if detail != "" {
		detail = ": " + detail
	}
	fmt.Fprintf(c.out, "PASS %s%s (%d ms)\n", name, detail, ms)
	return true
}

func (c *checker) isolate(context.Context) (string, error) {
	syscall.Umask(0o077)
	// Orphans of the server reparent to us, so noLeftovers sees every descendant.
	if _, _, e := syscall.RawSyscall(syscall.SYS_PRCTL, prSetChildSubreaper, 1, 0); e != 0 {
		return "", failure("cannot become child subreaper")
	}
	cfg := c.cfg
	for _, p := range []string{cfg.t3, cfg.home, cfg.base, cfg.work} {
		if !filepath.IsAbs(p) || filepath.Clean(p) != p {
			return "", failure("paths must be absolute and clean")
		}
		for _, part := range strings.Split(p, "/") {
			if part == ".t3" && p != cfg.t3 {
				return "", failure("refusing a default T3 data directory")
			}
		}
	}
	if cfg.home == cfg.base || cfg.home == cfg.work || cfg.base == cfg.work {
		return "", failure("home, data and workspace must differ")
	}
	for _, p := range []string{cfg.home, cfg.base, filepath.Join(cfg.home, "tmp")} {
		if err := os.MkdirAll(p, 0o700); err != nil {
			return "", failure("cannot create private directory")
		}
		if err := privateDir(p); err != nil {
			return "", err
		}
	}
	if err := privateDir(cfg.work); err != nil {
		return "", err
	}
	return "", c.claimData()
}

// claimData refuses a data directory with anyone else's state in it, clears what an
// interrupted run left, and turns off T3's update checks, which would otherwise fetch
// a model manifest from the internet.
func (c *checker) claimData() error {
	mark := filepath.Join(c.cfg.base, marker)
	if _, err := os.Lstat(mark); err != nil {
		entries, err := os.ReadDir(c.cfg.base)
		if err != nil || len(entries) != 0 {
			return failure("data directory is not empty and not from t3check")
		}
		if os.WriteFile(mark, nil, 0o600) != nil {
			return failure("cannot mark data directory")
		}
	}
	userdata := filepath.Join(c.cfg.base, "userdata")
	if os.MkdirAll(userdata, 0o700) != nil {
		return failure("cannot create private directory")
	}
	if err := privateDir(userdata); err != nil {
		return err
	}
	c.owned = true
	if err := c.removeState(); err != nil {
		return err
	}
	settings := []byte(`{"enableProviderUpdateChecks":false}`)
	if os.WriteFile(filepath.Join(userdata, "settings.json"), settings, 0o600) != nil {
		return failure("cannot write settings")
	}
	return nil
}

// removeState deletes T3's database, which holds the startup pairing code.
func (c *checker) removeState() error {
	for _, suffix := range []string{"", "-wal", "-shm"} {
		err := os.Remove(filepath.Join(c.cfg.base, "userdata", "statev2.sqlite"+suffix))
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			return failure("cannot delete the T3 database")
		}
	}
	return nil
}

func privateDir(p string) error {
	st, err := os.Lstat(p)
	if err != nil {
		return failure("directory missing")
	}
	sys, ok := st.Sys().(*syscall.Stat_t)
	if !st.IsDir() || !ok || int(sys.Uid) != os.Getuid() {
		return failure("directory is a link or has another owner")
	}
	if st.Mode().Perm()&0o022 != 0 {
		return failure("directory is writable by others")
	}
	return nil
}

func (c *checker) env() []string {
	return []string{
		"HOME=" + c.cfg.home,
		"TMPDIR=" + filepath.Join(c.cfg.home, "tmp"),
		"PATH=/usr/bin:/bin",
		"T3CODE_TELEMETRY_ENABLED=false",
		"DO_NOT_TRACK=1",
	}
}

func (c *checker) command(ctx context.Context, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, c.cfg.t3, args...)
	cmd.Env, cmd.Dir = c.env(), c.cfg.work
	cmd.WaitDelay = 2 * time.Second
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGTERM}
	return cmd
}

// t3 runs one CLI command. Its stdout stays in memory and its stderr is discarded.
func (c *checker) t3(ctx context.Context, args ...string) ([]byte, bool) {
	ctx, cancel := context.WithTimeout(ctx, c.cfg.command)
	defer cancel()
	cmd := c.command(ctx, args...)
	var out capped
	cmd.Stdout = &out
	err := cmd.Run()
	return out.Bytes(), err == nil
}

type capped struct{ bytes.Buffer }

func (b *capped) Write(p []byte) (int, error) {
	if room := maxBody - b.Len(); room < len(p) {
		b.Buffer.Write(p[:room])
		return len(p), nil
	}
	return b.Buffer.Write(p)
}

func (c *checker) version(ctx context.Context) (string, error) {
	out, ok := c.t3(ctx, "--version")
	if !ok {
		return "", failure("t3 did not run")
	}
	if strings.TrimSpace(string(out)) != "t3 v"+wantVersion {
		return "", failure("t3 is not " + wantVersion)
	}
	return wantVersion, nil
}

func (c *checker) address() string { return net.JoinHostPort(host, strconv.Itoa(c.cfg.port)) }

func (c *checker) portFree(context.Context) (string, error) {
	l, err := net.Listen("tcp4", c.address())
	if err != nil {
		return "", failure("port is in use")
	}
	l.Close()
	return "", nil
}

func (c *checker) start(ctx context.Context) (string, error) {
	// The server outlives ctx so that a signal still reaches the orderly stop.
	cmd := c.command(context.Background(), "serve", "--host", host, "--port", strconv.Itoa(c.cfg.port),
		"--base-dir", c.cfg.base, "--no-browser")
	// Nil stdout and stderr are /dev/null: `serve` prints pairing details.
	if cmd.Start() != nil {
		return "", failure("server did not start")
	}
	c.server, c.exited = cmd, make(chan struct{})
	go func() { cmd.Wait(); close(c.exited) }()

	deadline := time.After(c.cfg.ready)
	for {
		// The port opens before startup finishes; until then every path answers 503.
		var d struct {
			ServerVersion string `json:"serverVersion"`
		}
		if status := c.get(ctx, "/.well-known/t3/environment", &d); status == http.StatusOK {
			if d.ServerVersion != wantVersion {
				return "", failure("server reports another version")
			}
			return "HTTP 200, server " + wantVersion, nil
		}
		select {
		case <-ctx.Done():
			return "", failure("interrupted")
		case <-c.exited:
			return "", failure("server exited early")
		case <-deadline:
			return "", failure("server was not ready in time")
		case <-time.After(200 * time.Millisecond):
		}
	}
}

func loopbackClient(port int) *http.Client {
	d := &net.Dialer{Timeout: 2 * time.Second}
	return &http.Client{
		Timeout: 10 * time.Second,
		// No proxy, no redirects, and one possible destination.
		Transport: &http.Transport{DisableKeepAlives: true,
			DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
				return d.DialContext(ctx, "tcp4", net.JoinHostPort(host, strconv.Itoa(port)))
			}},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
}

// get returns the status, or 0 if there was no usable answer.
func (c *checker) get(ctx context.Context, path string, into any) int {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "http://"+c.address()+path, nil)
	if err != nil {
		return 0
	}
	resp, err := c.client.Do(req)
	if err != nil {
		return 0
	}
	defer resp.Body.Close()
	if into != nil && resp.StatusCode == http.StatusOK {
		if json.NewDecoder(io.LimitReader(resp.Body, maxBody)).Decode(into) != nil {
			return 0
		}
	}
	return resp.StatusCode
}

func (c *checker) loopbackOnly(context.Context) (string, error) {
	addrs, err := listeners(c.cfg.port)
	if err != nil {
		// Android can deny /proc/net to a confined domain. Say so instead of guessing.
		return "", failure("cannot read /proc/net/tcp")
	}
	if len(addrs) != 1 || addrs[0] != loopbackHex {
		return "", failure("listener is not exactly 127.0.0.1")
	}
	return "1 listener", nil
}

// listeners returns the hex local addresses listening on port, over IPv4 and IPv6.
func listeners(port int) ([]string, error) {
	var found []string
	for _, name := range []string{"/proc/net/tcp", "/proc/net/tcp6"} {
		b, err := os.ReadFile(name)
		if errors.Is(err, os.ErrNotExist) && name == "/proc/net/tcp6" {
			continue // kernel without IPv6
		}
		if err != nil {
			return nil, err
		}
		found = append(found, parseListeners(string(b), port)...)
	}
	return found, nil
}

func parseListeners(table string, port int) []string {
	var found []string
	want := fmt.Sprintf("%04X", port)
	for _, line := range strings.Split(table, "\n") {
		f := strings.Fields(line)
		if len(f) < 4 || f[3] != tcpListen {
			continue
		}
		if addr, p, ok := strings.Cut(f[1], ":"); ok && p == want {
			found = append(found, addr)
		}
	}
	return found
}

func (c *checker) unauthenticated(ctx context.Context) (string, error) {
	var s struct {
		Authenticated *bool `json:"authenticated"`
	}
	if c.get(ctx, "/api/auth/session", &s) != http.StatusOK || s.Authenticated == nil {
		return "", failure("no session state")
	}
	if *s.Authenticated {
		return "", failure("request without credentials was authenticated")
	}
	if c.get(ctx, "/api/projects", nil) != http.StatusUnauthorized {
		return "", failure("projects API did not require authentication")
	}
	return "projects API HTTP 401", nil
}

func (c *checker) threads(ctx context.Context) (int, bool) {
	out, ok := c.t3(ctx, "thread", "list", "--base-dir", c.cfg.base, "--project", c.cfg.work, "--json")
	if !ok {
		return 0, false
	}
	var list []json.RawMessage
	if json.Unmarshal(out, &list) != nil || list == nil {
		return 0, false
	}
	return len(list), true
}

func (c *checker) projectAdd(ctx context.Context) (string, error) {
	// A project left here by anything else must not be mistaken for ours, or removed.
	if _, ok := c.threads(ctx); ok {
		return "", failure("workspace already has a project")
	}
	if _, ok := c.t3(ctx, "project", "add", "--base-dir", c.cfg.base, "--title", "t3check", c.cfg.work); !ok {
		return "", failure("project add failed")
	}
	c.added = true
	return "", nil
}

func (c *checker) threadList(ctx context.Context) (string, error) {
	n, ok := c.threads(ctx)
	if !ok {
		return "", failure("thread list failed")
	}
	if n != 0 {
		return "", failure("new project already has threads")
	}
	return "0 threads", nil
}

func (c *checker) projectRemove(ctx context.Context) (string, error) {
	if _, ok := c.t3(ctx, "project", "remove", "--base-dir", c.cfg.base, c.cfg.work); !ok {
		return "", failure("project remove failed")
	}
	c.added = false
	if _, ok := c.threads(ctx); ok {
		return "", failure("project is still listed")
	}
	select {
	case <-c.exited:
		return "", failure("server exited during the check")
	default:
		return "", nil
	}
}

func (c *checker) stopServer() (string, error) {
	select {
	case <-c.exited:
		return "", failure("server had already exited")
	default:
	}
	c.server.Process.Signal(syscall.SIGTERM)
	select {
	case <-c.exited:
	case <-time.After(c.cfg.stop):
		c.server.Process.Kill()
		<-c.exited
		return "", failure("server ignored SIGTERM and was killed")
	}
	if !c.server.ProcessState.Success() {
		return "", failure("server exited with an error")
	}
	return "SIGTERM, exit 0", nil
}

// noLeftovers waits for every descendant to go. No exec.Cmd is running by now, so
// reaping any child here is safe.
func (c *checker) noLeftovers() (string, error) {
	leftover := !reap(c.cfg.drainTime)
	if leftover {
		// Killing a parent hands its children to us, so repeat until none remain.
		for i := 0; i < 20; i++ {
			for _, pid := range children() {
				syscall.Kill(pid, syscall.SIGKILL)
			}
			if reap(250 * time.Millisecond) {
				break
			}
		}
		return "", failure("a child process outlived the server and was killed")
	}
	if c.server == nil {
		return "0 processes", nil
	}
	if addrs, err := listeners(c.cfg.port); err != nil || len(addrs) != 0 {
		return "", failure("port still has a listener")
	}
	return "0 processes, 0 listeners", nil
}

// reap collects children until none remain (true) or the time is up (false).
func reap(limit time.Duration) bool {
	for end := time.Now().Add(limit); ; {
		pid, err := syscall.Wait4(-1, nil, syscall.WNOHANG, nil)
		switch {
		case err == syscall.ECHILD:
			return true
		case pid > 0 || err == syscall.EINTR:
			continue
		case time.Now().After(end):
			return false
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func children() []int {
	var pids []int
	stats, _ := filepath.Glob("/proc/[0-9]*/stat")
	for _, name := range stats {
		b, err := os.ReadFile(name)
		if err != nil {
			continue
		}
		// The command name may contain spaces and parentheses; the last ')' ends it.
		f := strings.Fields(string(b[bytes.LastIndexByte(b, ')')+1:]))
		if len(f) > 1 && f[1] == strconv.Itoa(os.Getpid()) {
			if pid, err := strconv.Atoi(filepath.Base(filepath.Dir(name))); err == nil {
				pids = append(pids, pid)
			}
		}
	}
	return pids
}
