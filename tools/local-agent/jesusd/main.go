// Command jesusd runs the genuine T3 Code server on this phone and lets the JesusOS
// assistant list, create and open threads through t3bridge.
//
// Android init starts it after the first unlock under its own UID and SELinux domain.
// It logs only fixed words: never output of T3, credentials or user content.
// See README.md for the contract.
package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"syscall"
	"time"
)

const (
	runtimeID  = 5901 // UID and GID
	binDir     = "/product/bin/jos"
	dataDir    = "/data/misc_ce/0/jesusos"
	socketName = "@org.jesusos.t3.v1"

	startTime = 90 * time.Second
	stopTime  = 10 * time.Second
	// The bridge stops itself after 120 seconds and then still revokes its session.
	bridgeTime  = 150 * time.Second
	bridgeGrace = 20 * time.Second
)

// stage is a fixed failure. Underlying errors are dropped, because they could quote
// private paths or text.
type stage string

func (s stage) Error() string { return string(s) }

// daemon is one T3 server together with what its bridge calls need.
type daemon struct {
	peers                 peerHub
	channels              peerChannels
	t3, bridge            string
	home, base, tmp, work string
	port                  int
	secret                string
	server                *exec.Cmd
	exited                chan struct{} // closed when the server is gone
}

func main() {
	// Pdeathsig follows the thread that started the child, and the main thread lives
	// as long as the process.
	runtime.LockOSThread()
	if err := run(); err != nil {
		os.Stderr.WriteString("jesusd: " + err.Error() + "\n")
		// init records the exit status even when stderr is unavailable.
		for i, reason := range []stage{"wrong identity", "cannot disable core dumps", "data directory refused", "settings refused", "no port", "cannot start server", "server not ready", "socket unavailable", "server exited", "socket failed"} {
			if err == reason {
				os.Exit(10 + i)
			}
		}
		os.Exit(1)
	}
}

func run() error {
	if len(os.Args) != 1 || os.Getuid() != runtimeID || os.Geteuid() != runtimeID ||
		os.Getgid() != runtimeID || os.Getegid() != runtimeID {
		return stage("wrong identity")
	}
	syscall.Umask(0o077)
	// T3 and the bridge hold secrets in memory; children inherit this.
	if syscall.Setrlimit(syscall.RLIMIT_CORE, &syscall.Rlimit{}) != nil {
		return stage("cannot disable core dumps")
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()

	d := &daemon{channels: make(peerChannels), t3: binDir + "/t3", bridge: binDir + "/t3bridge"}
	if err := d.prepare(dataDir); err != nil {
		return err
	}
	// Threads on this phone work without a provider.
	if a := phoneAccount(); d.openNetwork(ctx, a.certs, a.dial) != nil {
		os.Stderr.WriteString("jesusd: no provider network\n")
	}
	if err := d.preparePeer(ctx, binDir+"/jesus-peer-guard"); err != nil {
		return stage("peer quarantine unavailable")
	}
	defer func() { d.peers.route.close() }()
	if err := d.start(); err != nil {
		return err
	}
	defer d.stop()
	if err := d.ready(ctx); err != nil {
		return err
	}
	// The assistant's threads work without the web UI.
	w, err := d.startWeb()
	if err != nil {
		os.Stderr.WriteString("jesusd: no web gateway\n")
	} else {
		defer w.close()
	}
	l, err := net.Listen("unix", socketName)
	if err != nil {
		return stage("socket unavailable")
	}
	failed := make(chan struct{})
	s := newService(trusted, d.operations(w))
	s.stream = d.streamReply
	s.peer = d.peerCommand
	s.channels = d.channels
	go func() { s.serve(l); close(failed) }()
	select {
	case <-ctx.Done():
		return nil
	case <-d.exited:
		return stage("server exited")
	case <-failed:
		return stage("socket failed")
	}
}

// prepare creates the private directories and, once, T3's settings.
func (d *daemon) prepare(home string) error {
	if !private(home) {
		return stage("data directory refused")
	}
	d.home = home
	d.base, d.tmp, d.work = filepath.Join(home, "t3"), filepath.Join(home, "tmp"), filepath.Join(home, "Projects")
	state := filepath.Join(d.base, "userdata")
	for _, dir := range []string{d.base, d.tmp, d.work, state} {
		if err := os.Mkdir(dir, 0o700); err != nil && !errors.Is(err, os.ErrExist) || !private(dir) {
			return stage("data directory refused")
		}
	}
	// Keep existing settings, which may have been changed in T3. The rename means that
	// a crash cannot leave a half-written file behind.
	settings := filepath.Join(state, "settings.json")
	// The upstream default is full access. Seed an approval requirement once, including
	// on images with the old minimal settings. An explicit user choice always wins.
	values := map[string]json.RawMessage{"enableProviderUpdateChecks": json.RawMessage("false")}
	if st, err := os.Lstat(settings); err == nil {
		if !st.Mode().IsRegular() || st.Size() > 16<<20 {
			return stage("settings refused")
		}
		data, err := os.ReadFile(settings)
		values = nil
		if err != nil || json.Unmarshal(data, &values) != nil || values == nil {
			return stage("settings refused")
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return stage("settings refused")
	}
	marker := filepath.Join(state, ".quick-chats-seeded")
	_, statErr := os.Lstat(marker)
	first := os.IsNotExist(statErr)
	seeded := first && seedQuickChats(values)
	themed := seedTheme(state, values)
	if _, set := values["defaultRuntimeMode"]; !set {
		values["defaultRuntimeMode"] = json.RawMessage(`"approval-required"`)
	} else if !themed && !seeded && !first {
		return nil
	}
	data, err := json.Marshal(values)
	if err != nil || publish(settings, data) != nil {
		return stage("settings refused")
	}
	if first {
		// Remember an explicit opt-out too, even if T3 later omits both defaults.
		_ = publish(marker, []byte("1"))
	}
	return nil
}

// publish makes the completed file visible atomically within its private directory.
func publish(path string, data []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".jesusd-*")
	if err != nil {
		return err
	}
	_, err = f.Write(data)
	if closed := f.Close(); err == nil {
		err = closed
	}
	if err != nil {
		return err
	}
	return os.Rename(f.Name(), path)
}

// private reports whether path is a real directory that only this UID can use.
func private(path string) bool {
	st, err := os.Lstat(path)
	return err == nil && st.IsDir() && st.Mode().Perm() == 0o700 &&
		int(st.Sys().(*syscall.Stat_t).Uid) == os.Getuid()
}

func secret() string {
	var b [32]byte
	rand.Read(b[:]) // never fails: Go stops the program instead
	return hex.EncodeToString(b[:])
}

func (d *daemon) env() []string {
	return []string{"HOME=" + d.home, "TMPDIR=" + d.tmp, "PATH=" + binDir + ":/system/bin",
		"SHELL=/system/bin/sh", "LD_LIBRARY_PATH=" + binDir, "T3CODE_TELEMETRY_ENABLED=false", "DO_NOT_TRACK=1", "LANG=C.UTF-8"}
}

// start launches T3 as t3bridge/README.md specifies. Call it from the main thread.
func (d *daemon) start() error {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return stage("no port")
	}
	// Another program may take the port before T3 does. Then T3 fails or the bridge
	// refuses the impostor, and init starts us again.
	d.port = l.Addr().(*net.TCPAddr).Port
	l.Close()

	d.secret = secret()
	unused := secret()
	boot, err := json.Marshal(map[string]any{"mode": "desktop", "noBrowser": true, "port": d.port,
		"host": "127.0.0.1", "desktopBootstrapToken": unused, "desktopBootstrapSecret": unused,
		"desktopReadinessSecret": d.secret, "tailscaleServeEnabled": false, "tailscaleServePort": 443})
	if err != nil {
		return stage("cannot start server")
	}
	d.server = exec.Command(d.t3, "serve", "--mode", "web", "--host", "127.0.0.1", "--port", strconv.Itoa(d.port),
		"--base-dir", d.base, "--no-browser", "--bootstrap-fd", "0")
	d.server.Env, d.server.Dir = append(d.env(), codexArgs()), d.work
	d.server.Stdin = bytes.NewReader(append(boot, '\n'))
	// Stdout and stderr stay nil, which is /dev/null: serve prints pairing details.
	d.server.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	if d.server.Start() != nil {
		return stage("cannot start server")
	}
	d.exited = make(chan struct{})
	go func() { d.server.Wait(); close(d.exited) }()
	return nil
}

func (d *daemon) stop() {
	d.server.Process.Signal(syscall.SIGTERM)
	select {
	case <-d.exited:
	case <-time.After(stopTime):
		d.server.Process.Kill()
		<-d.exited
	}
}

// ready waits for T3. The first list that succeeds also creates the "This phone" project.
func (d *daemon) ready(ctx context.Context) error {
	ctx, cancel := context.WithTimeout(ctx, startTime)
	defer cancel()
	go func() {
		select {
		case <-d.exited:
			cancel()
		case <-ctx.Done():
		}
	}()
	for ctx.Err() == nil {
		reply := d.call(ctx, "list", []byte(`{"operation":"list"}`+"\n"))
		var r struct{ Error code }
		if json.Unmarshal(reply, &r) == nil && r.Error == "" {
			return nil
		}
		// Only a server that is still starting is worth another try.
		if ctx.Err() == nil && r.Error != errUnavailable {
			return stage("server refused: " + string(r.Error))
		}
		select {
		case <-ctx.Done():
		case <-time.After(300 * time.Millisecond):
		}
	}
	return stage("server not ready")
}

// operations handles the local client and leaves thread operations to the bridge.
func (d *daemon) operations(w *web) func(context.Context, string, []byte) []byte {
	return func(ctx context.Context, operation string, line []byte) []byte {
		// The cover only needs to know whether a sign-in is saved. Never open
		// the credentials or start a provider on resume. This is a UI hint,
		// not a check for a valid session or permission to run a task.
		if operation == "account" {
			a := account{home: d.home}
			if a.saved() {
				return []byte(`{"signedIn":true}` + "\n")
			}
			return []byte(`{"signedIn":false}` + "\n")
		}
		switch operation {
		case "models", "linkedModels":
			return d.models(ctx, operation == "linkedModels")
		case "quickSupport":
			return []byte("{\"available\":true}\n")
		case "quickHistory", "quickPromote":
			var r struct{ ThreadID string }
			if json.Unmarshal(line, &r) != nil {
				return failure(errRequest)
			}
			return d.quick(ctx, r.ThreadID)
		case "quickPicture":
			var r struct{ ThreadID, Path string }
			if json.Unmarshal(line, &r) != nil {
				return failure(errRequest)
			}
			return d.quickPicture(ctx, r.ThreadID, r.Path)
		}
		if operation != "web" {
			return d.call(ctx, operation, line)
		}
		if w == nil {
			return failure(errUnavailable)
		}
		return w.open(ctx)
	}
}

// call runs the bridge exactly once and returns one line. It never tries again: the
// first attempt may have created a thread.
func (d *daemon) call(ctx context.Context, operation string, line []byte) []byte {
	ctx, cancel := context.WithTimeout(ctx, bridgeTime)
	defer cancel()
	cmd := exec.CommandContext(ctx, d.bridge)
	cmd.Env = append(d.env(), "T3_BIN="+d.t3, "T3_BASE_DIR="+d.base, "T3_WORK="+d.work,
		"T3_PORT="+strconv.Itoa(d.port), "T3_READINESS_SECRET="+d.secret)
	cmd.Dir = d.work
	cmd.Stdin = bytes.NewReader(line)
	out := &capped{}
	cmd.Stdout = out
	cmd.Cancel = func() error { return cmd.Process.Signal(syscall.SIGTERM) }
	cmd.WaitDelay = bridgeGrace
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	runtime.LockOSThread()
	err := cmd.Run()
	runtime.UnlockOSThread()
	return reply(operation, out, err == nil)
}
