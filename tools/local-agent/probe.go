// Command probe checks that the Codex app-server installed inside the guest
// works offline over stdio JSON-RPC: it creates two threads in separate
// workspaces, confirms both reach local storage, restarts the server and
// resumes them. With --mcp it also calls phone_status on the MCP server
// configured as "phone".
//
// It never starts a model turn, signs in or opens a listener. Output is a fixed
// vocabulary of stages, statuses, reasons and timings; server text, thread IDs,
// paths and stderr are never printed.
//
// Build: CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o probe probe.go
package main

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"syscall"
	"time"
)

const (
	codexVersion = "0.180.0"
	mcpServer    = "phone"
	mcpTool      = "phone_status"
	maxMessage   = 16 << 20
	maxRollout   = 64 << 20
)

// reason is the only error detail that may be printed.
type reason string

func (r reason) Error() string { return string(r) }

const (
	errSpawn     = reason("spawn_failed")
	errTimeout   = reason("timeout")
	errClosed    = reason("server_closed")
	errRPC       = reason("rpc_error")
	errProtocol  = reason("bad_response")
	errVersion   = reason("version_mismatch")
	errHome      = reason("codex_home_mismatch")
	errIdentity  = reason("thread_mismatch")
	errWorkspace = reason("workspace_error")
	errStorage   = reason("storage_mismatch")
	errTool      = reason("tool_error")
	errExit      = reason("unclean_exit")
)

type options struct {
	codex, codexHome, work string
	timeout                time.Duration
	mcp                    bool
}

type message struct {
	ID     json.RawMessage `json:"id"`
	Method string          `json:"method"`
	Result json.RawMessage `json:"result"`
	Error  json.RawMessage `json:"error"`
}

// client is one app-server process. Calls are strictly sequential.
type client struct {
	cmd     *exec.Cmd
	in      io.WriteCloser
	msgs    chan message
	readErr error // set before msgs closes
	stop    chan struct{}
	nextID  int
	timeout time.Duration
}

// offlineArgs keep the server off the network. Starting a thread otherwise
// pre-warms a connection to the model provider, and the features listed fetch
// remote data. The unreachable provider is only recorded on the probe's own
// threads; requires_openai_auth keeps account/read reporting a real sign-in.
var offlineArgs = []string{
	"--disable", "plugins", "--disable", "remote_plugin",
	"--disable", "apps", "--disable", "statsig_gates",
	"-c", "analytics.enabled=false", "-c", "check_for_update_on_startup=false",
	"-c", `model_provider="probe_offline"`,
	"-c", `model_providers.probe_offline={name="probe_offline",base_url="http://127.0.0.1:9/v1",` +
		`wire_api="responses",requires_openai_auth=true,supports_websockets=false}`,
}

func startClient(o options, cwd string) (*client, error) {
	cmd := exec.Command(o.codex, append([]string{"app-server", "--stdio"}, offlineArgs...)...)
	cmd.Dir = cwd
	// Explicit environment, so no API key or token can be inherited.
	cmd.Env = []string{
		"PATH=/usr/local/bin:/usr/bin:/bin",
		"HOME=" + filepath.Dir(o.codexHome),
		"CODEX_HOME=" + o.codexHome,
		"LANG=C.UTF-8",
	}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, errSpawn
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		return nil, errSpawn
	}
	if cmd.Start() != nil {
		return nil, errSpawn
	}
	c := &client{cmd: cmd, in: in, msgs: make(chan message), stop: make(chan struct{}), timeout: o.timeout}
	go c.read(out)
	return c, nil
}

func (c *client) read(out io.Reader) {
	// Keep draining, so late output cannot block the server's own shutdown.
	defer io.Copy(io.Discard, out)
	defer close(c.msgs)
	s := bufio.NewScanner(out)
	s.Buffer(make([]byte, 64<<10), maxMessage)
	for s.Scan() {
		if len(bytes.TrimSpace(s.Bytes())) == 0 {
			continue
		}
		var m message
		if json.Unmarshal(s.Bytes(), &m) != nil {
			c.readErr = errProtocol
			return
		}
		select {
		case c.msgs <- m:
		case <-c.stop:
			return
		}
	}
	c.readErr = errClosed
	if errors.Is(s.Err(), bufio.ErrTooLong) {
		c.readErr = errProtocol
	}
}

func (c *client) send(v any, deadline <-chan time.Time) error {
	b, err := json.Marshal(v)
	if err != nil {
		return errProtocol
	}
	done := make(chan error, 1)
	go func() { _, err := c.in.Write(append(b, '\n')); done <- err }()
	select {
	case err := <-done:
		if err != nil {
			return errClosed
		}
		return nil
	case <-deadline:
		return errTimeout
	}
}

func (c *client) call(method string, params, result any) error {
	c.nextID++
	id := fmt.Sprint(c.nextID)
	timer := time.NewTimer(c.timeout)
	defer timer.Stop()
	req := map[string]any{"jsonrpc": "2.0", "id": c.nextID, "method": method, "params": params}
	if err := c.send(req, timer.C); err != nil {
		return err
	}
	for {
		select {
		case <-timer.C:
			return errTimeout
		case m, ok := <-c.msgs:
			switch {
			case !ok:
				return c.readErr
			case m.Method != "" && len(m.ID) > 0:
				// The server is asking for approval, credentials or input.
				// This client grants nothing.
				no := map[string]any{"jsonrpc": "2.0", "id": m.ID,
					"error": map[string]any{"code": -32601, "message": "unsupported"}}
				if err := c.send(no, timer.C); err != nil {
					return err
				}
			case m.Method != "" || string(m.ID) != id:
				// Notification or unrelated response.
			case len(m.Error) > 0 && string(m.Error) != "null":
				return errRPC
			case len(m.Result) == 0:
				return errProtocol
			case result != nil && json.Unmarshal(m.Result, result) != nil:
				return errProtocol
			default:
				return nil
			}
		}
	}
}

func (c *client) initialize(o options) error {
	var r struct {
		UserAgent string `json:"userAgent"`
		CodexHome string `json:"codexHome"`
	}
	err := c.call("initialize", map[string]any{
		"clientInfo":   map[string]any{"name": "jesusos_local_probe", "version": "1"},
		"capabilities": map[string]any{"experimentalApi": true},
	}, &r)
	if err != nil {
		return err
	}
	if !strings.Contains(r.UserAgent, "/"+codexVersion+" ") {
		return errVersion
	}
	if !samePath(r.CodexHome, o.codexHome) {
		return errHome
	}
	timer := time.NewTimer(c.timeout)
	defer timer.Stop()
	return c.send(map[string]any{"jsonrpc": "2.0", "method": "initialized"}, timer.C)
}

// close ends the session by closing stdin, as a client would, and requires a
// clean exit. A server that ignores it is killed with its process group.
func (c *client) close() error {
	c.in.Close()
	close(c.stop)
	done := make(chan error, 1)
	go func() { done <- c.cmd.Wait() }()
	select {
	case err := <-done:
		if err != nil {
			return errExit
		}
		return nil
	case <-time.After(min(c.timeout, 15*time.Second)):
		syscall.Kill(-c.cmd.Process.Pid, syscall.SIGKILL)
		<-done
		return errTimeout
	}
}

type thread struct {
	ID        string `json:"id"`
	Cwd       string `json:"cwd"`
	Path      string `json:"path"`
	Ephemeral bool   `json:"ephemeral"`
}

// workspace is one local thread and what must be found in its storage.
type workspace struct {
	dir     string
	thread  thread
	markers []string
}

var uuid = regexp.MustCompile(`^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$`)

func (w *workspace) start(c *client) error {
	t, err := threadCall(c, "thread/start", map[string]any{
		"cwd": w.dir, "sandbox": "read-only", "approvalPolicy": "never", "ephemeral": false})
	if err != nil {
		return err
	}
	if !uuid.MatchString(t.ID) || !samePath(t.Cwd, w.dir) || t.Path == "" || t.Ephemeral {
		return errIdentity
	}
	w.thread = t
	return nil
}

// same runs a method that must return the thread created by start.
func (w *workspace) same(c *client, method string) error {
	p := map[string]any{"threadId": w.thread.ID}
	if method == "thread/resume" {
		p["excludeTurns"] = true
	}
	t, err := threadCall(c, method, p)
	if err != nil {
		return err
	}
	if t.ID != w.thread.ID || t.Path != w.thread.Path || !samePath(t.Cwd, w.dir) {
		return errIdentity
	}
	return nil
}

func threadCall(c *client, method string, params any) (thread, error) {
	var r struct {
		Thread thread `json:"thread"`
	}
	err := c.call(method, params, &r)
	return r.Thread, err
}

// persist adds a random user item to the thread's history. Codex writes the
// rollout only once a thread has an item, and this does so without a turn.
func (w *workspace) persist(c *client) error {
	b := make([]byte, 16)
	rand.Read(b)
	marker := "probe-" + hex.EncodeToString(b)
	err := c.call("thread/inject_items", map[string]any{"threadId": w.thread.ID, "items": []any{
		map[string]any{"type": "message", "role": "user",
			"content": []any{map[string]any{"type": "input_text", "text": marker}}},
	}}, nil)
	if err == nil {
		w.markers = append(w.markers, marker)
	}
	return err
}

// verifyStorage reads the rollout directly, without trusting the server: it must
// be a regular file under CODEX_HOME/sessions, be headed by this thread's ID and
// workspace, and hold this thread's markers but not the other thread's.
func (w *workspace) verifyStorage(o options, other *workspace) error {
	root, err := filepath.EvalSymlinks(filepath.Join(o.codexHome, "sessions"))
	if err != nil {
		return errStorage
	}
	path, err := filepath.EvalSymlinks(w.thread.Path)
	if err != nil || !strings.HasPrefix(path, root+"/") {
		return errStorage
	}
	st, err := os.Stat(path)
	if err != nil || !st.Mode().IsRegular() || st.Size() > maxRollout {
		return errStorage
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return errStorage
	}
	head, _, _ := bytes.Cut(data, []byte("\n"))
	var meta struct {
		Type    string `json:"type"`
		Payload struct {
			ID  string `json:"id"`
			Cwd string `json:"cwd"`
		} `json:"payload"`
	}
	if json.Unmarshal(head, &meta) != nil || meta.Type != "session_meta" ||
		meta.Payload.ID != w.thread.ID || !samePath(meta.Payload.Cwd, w.dir) {
		return errStorage
	}
	for _, m := range w.markers {
		if !bytes.Contains(data, []byte(m)) {
			return errStorage
		}
	}
	for _, m := range other.markers {
		if bytes.Contains(data, []byte(m)) {
			return errStorage
		}
	}
	return nil
}

func callPhoneStatus(c *client, threadID string) error {
	var r struct {
		Content []json.RawMessage `json:"content"`
		IsError bool              `json:"isError"`
	}
	err := c.call("mcpServer/tool/call", map[string]any{
		"threadId": threadID, "server": mcpServer, "tool": mcpTool, "arguments": map[string]any{}}, &r)
	if err != nil {
		return err
	}
	var item struct{ Type, Text string }
	var state map[string]string
	if r.IsError || len(r.Content) != 1 ||
		json.Unmarshal(r.Content[0], &item) != nil || item.Type != "text" ||
		json.Unmarshal([]byte(item.Text), &state) != nil || len(state) != 1 ||
		(state["state"] != "idle" && state["state"] != "disabled") {
		return errTool
	}
	return nil
}

func samePath(a, b string) bool {
	x, errX := filepath.EvalSymlinks(a)
	y, errY := filepath.EvalSymlinks(b)
	return errX == nil && errY == nil && x == y
}

func probe(o options, out io.Writer) (err error) {
	begin, passed := time.Now(), 0
	var c *client
	defer func() {
		if c != nil { // only after a failed stage
			c.close()
		}
		result := "ok"
		if err != nil {
			result = "failed"
		}
		fmt.Fprintf(out, "result=%s stages_passed=%d ms=%d\n", result, passed, time.Since(begin).Milliseconds())
	}()
	// step runs one stage; after a failure the remaining stages are skipped.
	step := func(name string, f func() error) {
		if err != nil {
			return
		}
		t := time.Now()
		err = f()
		ms := time.Since(t).Milliseconds()
		if err == nil {
			passed++
			fmt.Fprintf(out, "stage=%s status=ok ms=%d\n", name, ms)
			return
		}
		var r reason
		if !errors.As(err, &r) {
			r = "internal"
		}
		fmt.Fprintf(out, "stage=%s status=failed reason=%s ms=%d\n", name, r, ms)
	}
	stop := func() error {
		old := c
		c = nil
		return old.close()
	}

	a := &workspace{dir: filepath.Join(o.work, "probe-a")}
	b := &workspace{dir: filepath.Join(o.work, "probe-b")}
	each := func(f func(w, other *workspace) error) error {
		if err := f(a, b); err != nil {
			return err
		}
		return f(b, a)
	}
	boot := func() (err error) {
		if c, err = startClient(o, a.dir); err != nil {
			return err
		}
		return c.initialize(o)
	}

	step("workspaces", func() error {
		return each(func(w, _ *workspace) error {
			if os.MkdirAll(w.dir, 0o700) != nil {
				return errWorkspace
			}
			return nil
		})
	})
	step("initialize", boot)
	auth := "signed_out"
	step("account_read", func() error {
		var r struct {
			Account json.RawMessage `json:"account"`
		}
		err := c.call("account/read", map[string]any{"refreshToken": false}, &r)
		if len(r.Account) > 0 && string(r.Account) != "null" {
			auth = "signed_in"
		}
		return err
	})
	if err == nil {
		fmt.Fprintf(out, "auth=%s\n", auth)
	}
	step("thread_start", func() error { return a.start(c) })
	step("second_workspace", func() error {
		if err := b.start(c); err != nil {
			return err
		}
		if a.thread.ID == b.thread.ID || a.thread.Path == b.thread.Path || samePath(a.dir, b.dir) {
			return errIdentity
		}
		return nil
	})
	step("thread_read", func() error {
		return each(func(w, _ *workspace) error { return w.same(c, "thread/read") })
	})
	step("thread_persist", func() error {
		return each(func(w, _ *workspace) error { return w.persist(c) })
	})
	if o.mcp {
		step("mcp_phone_status", func() error { return callPhoneStatus(c, a.thread.ID) })
	}
	step("shutdown", stop)
	step("storage", func() error {
		return each(func(w, other *workspace) error { return w.verifyStorage(o, other) })
	})
	step("restart", boot)
	// Read before resuming, so the answer comes from disk and not a loaded thread.
	step("read_after_restart", func() error {
		return each(func(w, _ *workspace) error { return w.same(c, "thread/read") })
	})
	step("resume", func() error {
		return each(func(w, _ *workspace) error { return w.same(c, "thread/resume") })
	})
	step("append_after_resume", func() error {
		return each(func(w, _ *workspace) error { return w.persist(c) })
	})
	if o.mcp {
		step("mcp_after_resume", func() error { return callPhoneStatus(c, a.thread.ID) })
	}
	step("final_shutdown", stop)
	step("final_storage", func() error {
		return each(func(w, other *workspace) error { return w.verifyStorage(o, other) })
	})
	return err
}

func run(args []string, out io.Writer) int {
	var o options
	f := flag.NewFlagSet("probe", flag.ContinueOnError)
	f.SetOutput(io.Discard)
	f.StringVar(&o.codex, "codex", "/usr/local/bin/codex", "")
	f.StringVar(&o.codexHome, "codex-home", "/home/agent/.codex", "")
	f.StringVar(&o.work, "work", "/work", "")
	f.DurationVar(&o.timeout, "timeout", 60*time.Second, "")
	f.BoolVar(&o.mcp, "mcp", false, "")
	if f.Parse(args) != nil || f.NArg() != 0 || o.timeout <= 0 ||
		!filepath.IsAbs(o.codex) || !filepath.IsAbs(o.codexHome) || !filepath.IsAbs(o.work) {
		fmt.Fprintln(out, "result=usage flags=--mcp,--timeout,--codex,--codex-home,--work")
		return 2
	}
	if probe(o, out) != nil {
		return 1
	}
	return 0
}

func main() { os.Exit(run(os.Args[1:], os.Stdout)) }
