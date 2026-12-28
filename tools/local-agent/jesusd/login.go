package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const (
	codexVersion = "0.180.0"
	// Codex builds this from its fixed issuer. Nothing else is ever shown to the user.
	loginURL = "https://auth.openai.com/codex/device"

	loginTime     = 16 * time.Minute // Codex itself gives up after 15
	loginWait     = 15 * time.Second // for an earlier login to stop
	statusTime    = 20 * time.Second
	codexCallTime = 45 * time.Second
	codexGrace    = 3 * time.Second
	maxCodexLine  = 1 << 20
	maxAuthFile   = 1 << 20
	maxStatus     = 4 << 10
	startTries    = 3
	startPause    = 2 * time.Second
)

var loginCode = regexp.MustCompile(`^[A-Z0-9]{3,8}(-[A-Z0-9]{3,8}){1,2}$`)

var errLogin = errors.New("login failed") // causes may quote private text, so they are dropped

// account reaches the sign-in of the official Codex in home/.codex.
type account struct {
	codex, home, path string
	certs             []string // directories with Android's CA certificates; the first usable one counts
	dial              func(ctx context.Context, host string) (net.Conn, error)
	limit, grace      time.Duration
	note              func(stage) // told why a login failed, in fixed words; may be nil
}

func phoneAccount() *account {
	return &account{codex: binDir + "/codex", home: dataDir, path: binDir + ":/system/bin",
		certs: []string{"/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts"},
		dial:  dialAndroid, limit: loginTime, grace: codexGrace,
		note: func(s stage) { os.Stderr.WriteString("jesusd: login: " + s.Error() + "\n") }}
}

// loginTurn allows one login at a time.
var loginTurn = make(chan struct{}, 1)

// login signs Codex in with a device code. See login.md for what it writes to conn.
// The caller has checked the peer and read its request, and closes conn afterwards.
func login(ctx context.Context, conn net.Conn) { phoneAccount().login(ctx, conn) }

// signedIn reports whether Codex holds an OpenAI sign-in. It makes no network request,
// so it cannot tell that OpenAI has revoked the sign-in.
func signedIn(ctx context.Context) bool { return phoneAccount().signedIn(ctx) }

func (a *account) login(ctx context.Context, conn net.Conn) {
	client, ok := conn.(*net.UnixConn)
	if !ok {
		return
	}
	ctx, cancel := context.WithTimeout(ctx, a.limit)
	defer cancel()
	go func() {
		tick := time.NewTicker(250 * time.Millisecond)
		defer tick.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-tick.C:
				if gone(client) {
					cancel()
					return
				}
			}
		}
	}()
	emit := func(v any) bool {
		line, err := json.Marshal(v)
		client.SetWriteDeadline(time.Now().Add(replyTime))
		if err == nil {
			_, err = client.Write(append(line, '\n'))
		}
		return err == nil
	}

	done := false
	select {
	case loginTurn <- struct{}{}:
		err := a.signIn(ctx, func(code string) bool {
			return emit(struct {
				URL  string `json:"url"`
				Code string `json:"code"`
			}{loginURL, code})
		})
		done = err == nil
		if !done && ctx.Err() != nil {
			a.tell("stopped by the client or the time limit")
		} else if s, ok := err.(stage); ok {
			a.tell(s)
		}
		<-loginTurn
	case <-ctx.Done():
	case <-time.After(loginWait):
		a.tell("another login is running")
	}
	emit(struct {
		SignedIn bool `json:"signedIn"`
	}{done})
}

func (a *account) tell(s stage) {
	if a.note != nil {
		a.note(s)
	}
}

// signIn returns nil once Codex is signed in. It calls show at most once.
func (a *account) signIn(ctx context.Context, show func(code string) bool) error {
	// Explicit sign-in can replace an expired or revoked local account.
	if ctx.Err() != nil {
		return errLogin
	}
	tmp, err := a.prepare()
	if err != nil {
		return stage("data directory refused")
	}
	ca := filepath.Join(tmp, "ca.pem")
	if err := writeCertificates(ca, a.certs); err != nil {
		return stage("no CA certificates")
	}
	relayCtx, stopRelay := context.WithCancel(ctx)
	defer stopRelay()
	proxy, err := startRelay(relayCtx, a.patientDial)
	if err != nil {
		return stage("no relay")
	}
	// Pdeathsig follows the thread that starts Codex.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	c, err := a.start(ctx, tmp, proxy, "CODEX_CA_CERTIFICATE="+ca, "SSL_CERT_FILE="+ca)
	if err != nil {
		return stage("cannot start Codex")
	}
	defer c.stop(a.grace)

	var r struct{ Type, LoginID, UserCode, VerificationURL string }
	// Nobody has seen a code yet, so a passing failure is worth another try.
	startCtx, stopStart := context.WithTimeout(ctx, codexCallTime)
	defer stopStart()
	for try := 1; ; try++ {
		c.refusal = ""
		if c.call(startCtx, "account/login/start", map[string]any{"type": "chatgptDeviceCode"}, &r) == nil {
			break
		}
		why := reason(c.refusal)
		if try == startTries || why != whyNetwork && why != whyDown {
			return stage("no code: ") + why
		}
		select {
		case <-startCtx.Done():
			return stage("no code: ") + why
		case <-time.After(startPause):
		}
	}
	pending := true
	defer func() {
		if pending {
			// Runs before stop, whose grace period lets Codex handle it.
			c.send(map[string]any{"id": 0, "method": "account/login/cancel", "params": map[string]any{"loginId": r.LoginID}})
		}
	}()
	if r.Type != "chatgptDeviceCode" || r.LoginID == "" || r.VerificationURL != loginURL ||
		!loginCode.MatchString(r.UserCode) {
		return stage("no code: unexpected form")
	}
	if !show(r.UserCode) {
		return stage("client left")
	}
	for {
		m, err := c.next(ctx)
		if err != nil {
			return stage("Codex stopped")
		}
		if m.Method != "account/login/completed" {
			continue
		}
		var p struct {
			LoginID string
			Success bool
			Error   string
		}
		if json.Unmarshal(m.Params, &p) != nil {
			return stage("not completed: unexpected form")
		}
		if p.LoginID != r.LoginID {
			continue
		}
		pending = false
		if !p.Success {
			return stage("not completed: ") + reason(p.Error)
		}
		break
	}
	// Report only what Codex can use again after a restart.
	if !a.signedIn(ctx) {
		return stage("sign-in not saved")
	}
	return nil
}

const (
	whyNetwork stage = "network failed"
	whyDown    stage = "provider unavailable"
)

// reason sorts an error message of Codex 0.180.0. The message itself may quote private
// text and goes nowhere.
func reason(message string) stage {
	if _, status, ok := strings.Cut(message, "failed with status "); ok {
		switch {
		case strings.HasPrefix(status, "429"):
			return "provider limits requests"
		case strings.HasPrefix(status, "5"):
			return whyDown
		}
		return "provider refused"
	}
	switch {
	case message == "":
		return "no answer from Codex"
	case strings.Contains(message, "error sending request"):
		return whyNetwork
	case strings.Contains(message, "timed out after 15 minutes"):
		return "code expired"
	case strings.Contains(message, "error decoding response"), strings.Contains(message, "invalid type"),
		strings.Contains(message, "missing field"):
		return "unexpected provider reply"
	}
	return "other failure"
}

func (a *account) signedIn(ctx context.Context) bool {
	if !a.saved() {
		return false
	}
	ctx, cancel := context.WithTimeout(ctx, statusTime)
	defer cancel()
	tmp, err := a.prepare()
	if err != nil {
		return false
	}
	// Nothing listens on port 1. The app-server's account/read would need the network.
	cmd := a.command(tmp, "http://127.0.0.1:1", "login", "status")
	var out bytes.Buffer
	cmd.Stderr = &limited{&out, maxStatus}
	cmd.WaitDelay = time.Second
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if cmd.Start() != nil {
		return false
	}
	defer context.AfterFunc(ctx, func() { cmd.Process.Kill() })()
	if cmd.Wait() != nil {
		return false
	}
	line, _, _ := strings.Cut(out.String(), "\n")
	// Bedrock and other providers have their own lines.
	return line == "Logged in using ChatGPT"
}

// limited drops what does not fit.
type limited struct {
	b    *bytes.Buffer
	left int
}

func (l *limited) Write(p []byte) (int, error) {
	n := min(len(p), l.left)
	l.left -= n
	l.b.Write(p[:n])
	return len(p), nil
}

func (a *account) codexHome() string { return filepath.Join(a.home, ".codex") }

// saved reports whether Codex has a private credentials file. It does not read it.
func (a *account) saved() bool {
	st, err := os.Lstat(filepath.Join(a.codexHome(), "auth.json"))
	return err == nil && st.Mode().IsRegular() && st.Mode().Perm()&0o077 == 0 && st.Size() > 0 &&
		st.Size() <= maxAuthFile && int(st.Sys().(*syscall.Stat_t).Uid) == os.Getuid()
}

// prepare makes the private directories and returns the one for temporary files.
func (a *account) prepare() (string, error) {
	parent := filepath.Join(a.home, "tmp")
	tmp := filepath.Join(parent, "login")
	if !private(a.home) {
		return "", errLogin
	}
	for _, dir := range []string{a.codexHome(), parent, tmp} {
		if err := os.Mkdir(dir, 0o700); err != nil && !errors.Is(err, os.ErrExist) || !private(dir) {
			return "", errLogin
		}
	}
	return tmp, nil
}

// appServer is one Codex app-server on private pipes. Use it from one goroutine.
type appServer struct {
	cmd   *exec.Cmd
	in    io.WriteCloser
	lines chan rpcMessage
	quit  chan struct{} // closed when nobody reads lines any more
	ended chan struct{} // closed at the end of its output
	id    int

	refusal string // message of the last error reply; it may quote private text
}

type rpcMessage struct {
	ID     json.RawMessage `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
	Result json.RawMessage `json:"result"`
	Error  json.RawMessage `json:"error"`
}

// command prepares Codex with an environment and settings that nothing can inherit.
func (a *account) command(tmp, proxy string, args ...string) *exec.Cmd {
	// Neither the user's settings nor a keyring may move the sign-in elsewhere.
	args = append(args, "-c", `model_provider="openai"`, "-c", `cli_auth_credentials_store="file"`,
		"-c", "analytics.enabled=false", "-c", "check_for_update_on_startup=false")
	for _, feature := range []string{"secret_auth_storage", "plugins", "remote_plugin", "apps", "hooks",
		"daemon_auto_start", "daemon_updates", "statsig_gates", "shell_snapshot"} {
		args = append(args, "--disable", feature)
	}
	cmd := exec.Command(a.codex, args...)
	cmd.Env = []string{"HOME=" + a.home, "CODEX_HOME=" + a.codexHome(), "TMPDIR=" + tmp, "PATH=" + a.path,
		"LANG=C.UTF-8", "RUST_LOG=off", "DO_NOT_TRACK=1", "HTTPS_PROXY=" + proxy, "HTTP_PROXY=" + proxy, "ALL_PROXY=" + proxy}
	cmd.Dir = tmp
	// Output that nobody reads goes to /dev/null. The group lets stop reach grandchildren.
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true, Pdeathsig: syscall.SIGKILL}
	return cmd
}

// start launches the app-server. The calling goroutine must stay locked to its thread
// until stop.
func (a *account) start(ctx context.Context, tmp, proxy string, env ...string) (*appServer, error) {
	cmd := a.command(tmp, proxy, "app-server", "--listen", "stdio://", "--log-dir", tmp)
	cmd.Env = append(cmd.Env, env...)
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, errLogin
	}
	out, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		return nil, errLogin
	}
	c := &appServer{cmd: cmd, in: in, lines: make(chan rpcMessage), quit: make(chan struct{}), ended: make(chan struct{})}
	go c.read(out)

	var r struct{ UserAgent, CodexHome string }
	err = c.call(ctx, "initialize", map[string]any{"clientInfo": map[string]any{"name": "jesusos", "version": "1"}}, &r)
	if err != nil || !strings.Contains(r.UserAgent, "/"+codexVersion+" ") || r.CodexHome != a.codexHome() ||
		c.send(map[string]any{"method": "initialized"}) != nil {
		c.stop(0)
		return nil, errLogin
	}
	return c, nil
}

func (c *appServer) read(out io.Reader) {
	defer close(c.ended)
	s := bufio.NewScanner(out)
	s.Buffer(nil, maxCodexLine)
	for s.Scan() {
		var m rpcMessage
		if json.Unmarshal(s.Bytes(), &m) != nil {
			continue // a stray line is not worth the login
		}
		select {
		case c.lines <- m:
		case <-c.quit: // keep reading, so that Codex can finish
		}
	}
}

func (c *appServer) send(v any) error {
	line, err := json.Marshal(v)
	if err == nil {
		_, err = c.in.Write(append(line, '\n'))
	}
	if err != nil {
		return errLogin
	}
	return nil
}

// next returns the next reply or notification. Requests from Codex are refused.
func (c *appServer) next(ctx context.Context) (rpcMessage, error) {
	for {
		select {
		case m := <-c.lines:
			if m.Method != "" && len(m.ID) != 0 {
				if c.send(map[string]any{"id": m.ID, "error": map[string]any{"code": -32601, "message": "unsupported"}}) != nil {
					return m, errLogin
				}
				continue
			}
			return m, nil
		case <-c.ended:
		case <-ctx.Done():
		}
		return rpcMessage{}, errLogin
	}
}

func (c *appServer) call(ctx context.Context, method string, params, result any) error {
	ctx, cancel := context.WithTimeout(ctx, codexCallTime)
	defer cancel()
	c.id++
	if c.send(map[string]any{"id": c.id, "method": method, "params": params}) != nil {
		return errLogin
	}
	for {
		m, err := c.next(ctx)
		if err != nil {
			return err
		}
		if m.Method != "" || string(m.ID) != strconv.Itoa(c.id) {
			continue
		}
		if len(m.Error) != 0 {
			var e struct{ Message string }
			json.Unmarshal(m.Error, &e)
			c.refusal = e.Message
			return errLogin
		}
		if len(m.Result) == 0 || json.Unmarshal(m.Result, result) != nil {
			return errLogin
		}
		return nil
	}
}

// stop ends Codex and everything it started.
func (c *appServer) stop(grace time.Duration) {
	close(c.quit)
	c.in.Close()
	select {
	case <-c.ended:
	case <-time.After(grace):
	}
	// Not reaped yet, so the group ID is still ours.
	syscall.Kill(-c.cmd.Process.Pid, syscall.SIGKILL)
	c.cmd.Wait()
}
