package main

import (
	"bytes"
	"context"
	"fmt"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"reflect"
	"strings"
	"syscall"
	"testing"
	"time"
)

const secret = "PAIRING-SECRET"

// A link named t3 to this test binary acts as a fake t3. $HOME/mode picks a fault.
func TestMain(m *testing.M) {
	if filepath.Base(os.Args[0]) == "t3" {
		os.Exit(fakeT3(os.Args[1:]))
	}
	os.Exit(m.Run())
}

func fakeT3(args []string) int {
	home := os.Getenv("HOME")
	b, _ := os.ReadFile(filepath.Join(home, "mode"))
	mode, project := string(b), filepath.Join(home, "project")
	fmt.Fprintln(os.Stderr, secret)
	if len(os.Environ()) != 5 {
		return 9
	}
	switch strings.Join(args[:min(2, len(args))], " ") {
	case "--version":
		if mode == "version" {
			fmt.Println("t3 v0.1.17", secret)
		} else {
			fmt.Println("t3 v0.1.18")
		}
	case "project add":
		if mode == "add" {
			return 1
		}
		os.WriteFile(project, nil, 0o600)
		fmt.Println(secret)
	case "project remove":
		if os.Remove(project) != nil {
			return 1
		}
	case "thread list":
		if _, err := os.Stat(project); err != nil {
			return 1
		}
		if mode == "threads" {
			fmt.Printf("[{\"title\":%q}]\n", secret)
		} else {
			fmt.Println("[]")
		}
	case "sleep":
		time.Sleep(time.Minute)
	default:
		return fakeServe(args, mode)
	}
	return 0
}

func fakeServe(args []string, mode string) int {
	fmt.Println(secret)
	addr := net.JoinHostPort(args[2], args[4])
	if mode == "wildcard" {
		addr = ":" + args[4]
	}
	userdata := filepath.Join(args[6], "userdata")
	settings, _ := os.ReadFile(filepath.Join(userdata, "settings.json"))
	if mode == "early" || string(settings) != `{"enableProviderUpdateChecks":false}` {
		return 3
	}
	for _, suffix := range []string{"", "-wal", "-shm"} {
		os.WriteFile(filepath.Join(userdata, "statev2.sqlite"+suffix), []byte(secret), 0o600)
	}
	if mode == "orphan" {
		cmd := exec.Command(os.Args[0], "sleep")
		cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
		cmd.Start()
	}
	term := make(chan os.Signal, 1)
	signal.Notify(term, syscall.SIGTERM)
	start := time.Now()
	reply := func(w http.ResponseWriter, code int, body string) {
		if time.Since(start) < 300*time.Millisecond {
			code, body = 503, `{"status":"`+secret+`"}`
		}
		w.WriteHeader(code)
		fmt.Fprint(w, body)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/.well-known/t3/environment", func(w http.ResponseWriter, _ *http.Request) {
		reply(w, 200, `{"serverVersion":"0.1.18","label":"`+secret+`"}`)
	})
	mux.HandleFunc("/api/auth/session", func(w http.ResponseWriter, _ *http.Request) {
		reply(w, 200, fmt.Sprintf(`{"authenticated":%t}`, mode == "open"))
	})
	mux.HandleFunc("/api/projects", func(w http.ResponseWriter, _ *http.Request) { reply(w, 401, secret) })
	go http.ListenAndServe(addr, mux)
	for {
		<-term
		if mode != "stubborn" {
			return 0
		}
	}
}

func setup(t *testing.T, mode string) config {
	t.Helper()
	d := t.TempDir()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()
	cfg := config{t3: d + "/t3", home: d + "/home", base: d + "/base", work: d + "/work", port: port,
		ready: 10 * time.Second, command: 10 * time.Second,
		// Under -race the fake server spends a second in the race runtime at exit.
		stop: 3 * time.Second, drainTime: time.Second}
	for _, err := range []error{os.Symlink(exe, cfg.t3), os.Mkdir(cfg.home, 0o700),
		os.Mkdir(cfg.work, 0o700), os.WriteFile(cfg.home+"/mode", []byte(mode), 0o600)} {
		if err != nil {
			t.Fatal(err)
		}
	}
	return cfg
}

func check(t *testing.T, ctx context.Context, cfg config) (bool, string) {
	t.Helper()
	var out bytes.Buffer
	ok := run(ctx, cfg, &out)
	if strings.Contains(out.String(), secret) {
		t.Fatal("report leaked t3 output")
	}
	if pids := children(); len(pids) != 0 {
		t.Fatalf("%d children left", len(pids))
	}
	if addrs, _ := listeners(cfg.port); len(addrs) != 0 {
		t.Fatal("listener left")
	}
	if left, _ := filepath.Glob(cfg.base + "/userdata/statev2.sqlite*"); len(left) != 0 {
		t.Fatal("pairing database left")
	}
	return ok, out.String()
}

func TestRun(t *testing.T) {
	for mode, want := range map[string]string{
		"":         "RESULT pass",
		"version":  "FAIL version: t3 is not 0.1.18",
		"early":    "FAIL server-ready: server exited early",
		"wildcard": "FAIL loopback-only: listener is not exactly 127.0.0.1",
		"open":     "FAIL unauthenticated: request without credentials was authenticated",
		"add":      "FAIL project-add: project add failed",
		"threads":  "FAIL thread-list: new project already has threads",
		"stubborn": "FAIL server-stop: server ignored SIGTERM and was killed",
		"orphan":   "FAIL no-leftovers: a child process outlived the server and was killed",
	} {
		t.Run("mode="+mode, func(t *testing.T) {
			cfg := setup(t, mode)
			ok, out := check(t, context.Background(), cfg)
			if ok != (mode == "") || !strings.Contains(out, want) {
				t.Fatalf("ok=%t\n%s", ok, out)
			}
			if _, err := os.Stat(cfg.home + "/project"); err == nil {
				t.Fatal("project left behind")
			}
		})
	}
}

func TestExistingProjectIsKept(t *testing.T) {
	cfg := setup(t, "")
	os.WriteFile(cfg.home+"/project", nil, 0o600)
	if ok, out := check(t, context.Background(), cfg); ok || !strings.Contains(out, "already has a project") {
		t.Fatal(out)
	}
	if _, err := os.Stat(cfg.home + "/project"); err != nil {
		t.Fatal("removed a project it did not add")
	}
}

func TestDataDirectoryOwnership(t *testing.T) {
	cfg := setup(t, "")
	db := cfg.base + "/userdata/statev2.sqlite"
	os.MkdirAll(cfg.base+"/userdata", 0o700)
	os.WriteFile(db, nil, 0o600)
	var out bytes.Buffer
	if run(context.Background(), cfg, &out) || !strings.Contains(out.String(), "not from t3check") {
		t.Fatal(out.String())
	}
	if _, err := os.Stat(db); err != nil {
		t.Fatal("deleted a database it did not create")
	}
	// With the marker, an interrupted run's state is cleared and the check passes.
	os.WriteFile(cfg.base+"/"+marker, nil, 0o600)
	for range 2 {
		if ok, out := check(t, context.Background(), cfg); !ok {
			t.Fatal(out)
		}
	}
}

func TestInterruptedStartStopsServer(t *testing.T) {
	cfg := setup(t, "")
	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancel()
	if ok, out := check(t, ctx, cfg); ok {
		t.Fatal(out)
	}
}

func TestBusyPort(t *testing.T) {
	cfg := setup(t, "")
	l, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", cfg.port))
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	var out bytes.Buffer
	if run(context.Background(), cfg, &out) || !strings.Contains(out.String(), "FAIL port-free: port is in use") {
		t.Fatal(out.String())
	}
}

func TestIsolationRefusals(t *testing.T) {
	for name, change := range map[string]func(*config){
		"default data": func(c *config) { c.base = filepath.Dir(c.base) + "/.t3" },
		"relative":     func(c *config) { c.home = "home" },
		"shared":       func(c *config) { c.base = c.work },
		"link":         func(c *config) { os.Symlink(c.work, c.base) },
		"writable":     func(c *config) { os.Chmod(c.work, 0o777) },
		"missing":      func(c *config) { os.Remove(c.work) },
	} {
		t.Run(name, func(t *testing.T) {
			cfg := setup(t, "")
			change(&cfg)
			if ok, out := check(t, context.Background(), cfg); ok || !strings.Contains(out, "FAIL isolation") {
				t.Fatal(out)
			}
		})
	}
}

func TestParseListeners(t *testing.T) {
	table := `  sl  local_address rem_address   st
   0: 0100007F:9417 00000000:0000 0A 0
   1: 00000000:9417 00000000:0000 0A 0
   2: 0100007F:9417 0100007F:1234 01 0
   3: 0100007F:0050 00000000:0000 0A 0
`
	if got := parseListeners(table, 37911); !reflect.DeepEqual(got, []string{"0100007F", "00000000"}) {
		t.Fatal(got)
	}
}
