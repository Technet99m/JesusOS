//go:build ignore

// Command offline is a test-only proof that a genuine Codex app-server runs its
// real turn loop inside the phone guest with no account and no network.
//
// It is NOT inference. The "model" is a scripted Responses API server on an
// ephemeral 127.0.0.1 port in this process, and nothing here is product logic.
// Codex itself does the turn streaming, the MCP call, the interruption, and the
// thread persistence. Output is JSON lines of fixed stage names, counts, and
// SHA-256 digests; identifiers and raw content are never printed.
//
// The directory also holds another command, so build this file by name:
// CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o offline offline.go
package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	wantVersion = "codex-cli 0.180.0"
	modelName   = "offline-fixture"
	toolName    = "phone_status"
	callID      = "call_offline_fixture"
	askStatus   = "offline fixture: read the phone status"
	askHang     = "offline fixture: stream until interrupted"
	askResume   = "offline fixture: continue the resumed thread"
	hangText    = "offline fixture partial "
	digestLead  = "offline fixture phone result sha256 "
	resumeLead  = "offline fixture resumed with sha256 "
	stepLimit   = 45 * time.Second
	totalLimit  = 4 * time.Minute
)

type options struct {
	codex, mcp, home, work string
	debug                  io.Writer // tests only; may contain raw protocol data
}

// failure carries a fixed code that is safe to print. Its cause goes to debug only.
type failure struct {
	code  string
	cause error
}

func (f *failure) Error() string { return f.code }

func fail(code string, cause error) error { return &failure{code, cause} }

type evidence struct {
	Stage  string `json:"stage"`
	OK     bool   `json:"ok"`
	Count  *int   `json:"count,omitempty"`
	SHA256 string `json:"sha256,omitempty"`
	Code   string `json:"code,omitempty"`
}

func main() {
	var o options
	flag.StringVar(&o.codex, "codex", "/usr/local/bin/codex", "Codex 0.180.0 executable")
	flag.StringVar(&o.mcp, "mcp", "/usr/local/bin/phone-mcp", "stdio MCP server providing phone_status")
	flag.StringVar(&o.home, "home", "/home/agent/offline", "root for fresh per-run profiles")
	flag.StringVar(&o.work, "work", "/work/offline", "root for fresh per-run workspaces")
	flag.Parse()
	if flag.NArg() != 0 {
		flag.Usage()
		os.Exit(2)
	}
	ctx, cancel := context.WithTimeout(context.Background(), totalLimit)
	defer cancel()
	if run(ctx, o, os.Stdout) != nil {
		os.Exit(1)
	}
}

// run performs the whole proof and always ends with a "done" or "failed" line.
func run(ctx context.Context, o options, out io.Writer) error {
	if o.debug == nil {
		o.debug = io.Discard
	}
	enc := json.NewEncoder(out)
	err := prove(ctx, o, func(stage string, count int, digest string) {
		e := evidence{Stage: stage, OK: true, SHA256: digest}
		if count >= 0 {
			e.Count = &count
		}
		enc.Encode(e)
	})
	if err != nil {
		code := "internal"
		var f *failure
		if errors.As(err, &f) {
			code = f.code
			fmt.Fprintln(o.debug, "failure:", f.code, f.cause)
		}
		enc.Encode(evidence{Stage: "failed", Code: code})
		return err
	}
	enc.Encode(evidence{Stage: "done", OK: true})
	return nil
}

func prove(ctx context.Context, o options, note func(string, int, string)) error {
	for _, p := range []string{o.codex, o.mcp, o.home, o.work} {
		if !filepath.IsAbs(p) {
			return fail("path_not_absolute", nil)
		}
	}
	codexSum, err := fileDigest(o.codex)
	if err != nil {
		return fail("codex_unreadable", err)
	}
	mcpSum, err := fileDigest(o.mcp)
	if err != nil {
		return fail("mcp_unreadable", err)
	}

	// A new directory per run guarantees an empty profile without deleting anything.
	profile, err := freshDir(o.home)
	if err != nil {
		return fail("profile_create", err)
	}
	workspace, err := freshDir(o.work)
	if err != nil {
		return fail("workspace_create", err)
	}
	codexHome := filepath.Join(profile, "codex")
	for _, d := range []string{codexHome, filepath.Join(profile, "tmp")} {
		if err := os.Mkdir(d, 0o700); err != nil {
			return fail("profile_create", err)
		}
	}
	env := []string{
		"HOME=" + profile,
		"CODEX_HOME=" + codexHome,
		"TMPDIR=" + filepath.Join(profile, "tmp"),
		"PATH=/usr/local/bin:/usr/bin:/bin",
	}

	version := exec.CommandContext(ctx, o.codex, "--version")
	version.Env, version.Dir = env, workspace
	text, err := version.Output()
	if err != nil {
		return fail("codex_version_run", err)
	}
	if strings.TrimSpace(string(text)) != wantVersion {
		return fail("codex_version_mismatch", nil)
	}
	note("codex_0_180_0", -1, codexSum)
	note("mcp_binary", -1, mcpSum)

	fake := newModel(o.debug)
	base, stopServer, err := fake.serve()
	if err != nil {
		return fail("loopback_listen", err)
	}
	defer stopServer()
	if err := os.WriteFile(filepath.Join(codexHome, "config.toml"), []byte(config(base, o.mcp)), 0o600); err != nil {
		return fail("config_write", err)
	}
	note("empty_profile", 0, "")

	// Process one: a tool turn, then an interrupted turn.
	first, err := launch(ctx, o, env, workspace)
	if err != nil {
		return err
	}
	defer first.kill()
	var started struct {
		Thread        struct{ ID string }
		ModelProvider string
	}
	if err := first.call(ctx, "thread/start", map[string]any{"cwd": workspace}, &started); err != nil {
		return err
	}
	if started.Thread.ID == "" || started.ModelProvider != "offline" {
		return fail("thread_start_shape", nil)
	}
	thread := started.Thread.ID
	note("app_server_no_account", 0, "")

	tool, err := first.turn(ctx, thread, askStatus, false)
	if err != nil {
		return err
	}
	if err := fake.err(); err != nil {
		return err
	}
	if tool.status != "completed" {
		return fail("tool_turn_status", nil)
	}
	if len(tool.results) != 1 {
		return fail("tool_call_count", nil)
	}
	digest, err := fake.checkToolResult(tool.results[0])
	if err != nil {
		return err
	}
	if tool.streamed != digestLead+digest || tool.final != tool.streamed {
		return fail("digest_stream_mismatch", nil)
	}
	note("mcp_phone_status_result", 1, digest)
	note("turn_streamed", tool.deltas, sum(tool.streamed))

	stopped, err := first.turn(ctx, thread, askHang, true)
	if err != nil {
		return err
	}
	if err := fake.err(); err != nil {
		return err
	}
	if stopped.status != "interrupted" {
		return fail("interrupt_status", nil)
	}
	select {
	case <-fake.hungUp:
	case <-time.After(stepLimit):
		return fail("interrupt_stream_left_open", nil)
	}
	note("turn_interrupted", stopped.deltas, "")
	if err := first.close(); err != nil {
		return err
	}
	note("app_server_stopped", 1, "")

	// Process two: only files under the profile connect it to the first.
	second, err := launch(ctx, o, env, workspace)
	if err != nil {
		return err
	}
	defer second.kill()
	var resumed struct {
		Thread struct {
			ID    string
			Turns []struct {
				Status string
				Items  []item
			}
		}
	}
	if err := second.call(ctx, "thread/resume", map[string]any{"threadId": thread}, &resumed); err != nil {
		return err
	}
	turns := resumed.Thread.Turns
	if resumed.Thread.ID != thread || len(turns) != 2 ||
		turns[0].Status != "completed" || turns[1].Status != "interrupted" {
		return fail("resume_history", nil)
	}
	sawAnswer := false
	for _, it := range turns[0].Items {
		sawAnswer = sawAnswer || it.Type == "agentMessage" && it.Text == tool.final
	}
	if !sawAnswer {
		return fail("resume_answer_missing", nil)
	}
	note("thread_resumed", len(turns), "")

	last, err := second.turn(ctx, thread, askResume, false)
	if err != nil {
		return err
	}
	if err := fake.err(); err != nil {
		return err
	}
	if last.status != "completed" || last.streamed != resumeLead+digest || last.final != last.streamed {
		return fail("resumed_turn_mismatch", nil)
	}
	if len(last.results) != 0 {
		return fail("resumed_turn_reran_tool", nil)
	}
	note("resumed_turn_streamed", last.deltas, sum(last.streamed))
	if err := second.close(); err != nil {
		return err
	}

	if _, err := os.Lstat(filepath.Join(codexHome, "auth.json")); !errors.Is(err, os.ErrNotExist) {
		return fail("auth_file_present", err)
	}
	requests, err := fake.finish()
	if err != nil {
		return err
	}
	note("fixture_requests", requests, "")
	return nil
}

func freshDir(root string) (string, error) {
	if err := os.MkdirAll(root, 0o700); err != nil {
		return "", err
	}
	return os.MkdirTemp(root, "run-")
}

func sum(s string) string {
	h := sha256.Sum256([]byte(s))
	return hex.EncodeToString(h[:])
}

func fileDigest(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func config(base, mcp string) string {
	// strconv.Quote is valid TOML for the plain paths and URL used here.
	return fmt.Sprintf(`model = %q
model_provider = "offline"
approval_policy = "never"
sandbox_mode = "read-only"
web_search = "disabled"
check_for_update_on_startup = false
cli_auth_credentials_store = "file"

[agents]
enabled = false

[analytics]
enabled = false

[history]
persistence = "none"

[features]
shell_tool = false
unified_exec = false
apps = false
plugins = false
remote_plugin = false
statsig_gates = false
goals = false
image_generation = false
browser_use = false
computer_use = false
in_app_browser = false
hooks = false
sleep_tool = false
enable_request_compression = false
model_catalog_in_context = false
model_catalog_lookup = false

[model_providers.offline]
name = "offline"
base_url = %s
wire_api = "responses"
requires_openai_auth = false
supports_websockets = false
request_max_retries = 0
stream_max_retries = 0

[mcp_servers.phone]
command = %s
required = true
enabled_tools = [%q]
default_tools_approval_mode = "approve"
`, modelName, strconv.Quote(base), strconv.Quote(mcp), toolName)
}

// ---- App-server client ----

type message struct {
	ID     json.RawMessage `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
	Result json.RawMessage `json:"result"`
	Error  json.RawMessage `json:"error"`
}

type item struct {
	Type, Text, Server, Tool, Status string
	Error                            json.RawMessage
	Result                           toolResult
}

type content struct{ Type, Text string }

type toolResult struct {
	Content           []content
	StructuredContent json.RawMessage
}

type client struct {
	cmd    *exec.Cmd
	in     io.WriteCloser
	lines  chan message
	debug  io.Writer
	nextID int
	held   []message // notifications that arrived while waiting for a response
	waited sync.Once
	waitE  error
}

func launch(ctx context.Context, o options, env []string, dir string) (*client, error) {
	cmd := exec.Command(o.codex, "app-server", "--strict-config", "--listen", "stdio://")
	cmd.Env, cmd.Dir, cmd.Stderr = env, dir, o.debug
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.WaitDelay = 5 * time.Second
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, fail("app_server_start", err)
	}
	outPipe, err := cmd.StdoutPipe()
	if err != nil {
		return nil, fail("app_server_start", err)
	}
	if err := cmd.Start(); err != nil {
		return nil, fail("app_server_start", err)
	}
	c := &client{cmd: cmd, in: in, lines: make(chan message, 4096), debug: o.debug}
	go func() {
		defer close(c.lines)
		r := bufio.NewReader(outPipe)
		for {
			line, err := r.ReadBytes('\n')
			if err != nil {
				return
			}
			fmt.Fprintf(c.debug, "<- %s", line)
			var m message
			if json.Unmarshal(line, &m) != nil {
				return
			}
			c.lines <- m
		}
	}()
	err = c.call(ctx, "initialize", map[string]any{
		"clientInfo": map[string]string{"name": "jesusos_offline_proof", "version": "1"},
	}, nil)
	if err == nil {
		err = c.send(map[string]any{"method": "initialized"})
	}
	var account struct {
		Account            json.RawMessage
		RequiresOpenaiAuth *bool
	}
	if err == nil {
		err = c.call(ctx, "account/read", map[string]any{"refreshToken": false}, &account)
	}
	if err == nil && (present(account.Account) || account.RequiresOpenaiAuth == nil || *account.RequiresOpenaiAuth) {
		err = fail("account_present", nil)
	}
	if err != nil {
		c.kill()
		return nil, err
	}
	return c, nil
}

func present(raw json.RawMessage) bool { return len(raw) != 0 && string(raw) != "null" }

func (c *client) send(v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return fail("app_server_write", err)
	}
	fmt.Fprintf(c.debug, "-> %s\n", b)
	if _, err := c.in.Write(append(b, '\n')); err != nil {
		return fail("app_server_write", err)
	}
	return nil
}

// read returns the next message. Codex asking this client for anything, such as
// an approval, is a failure: nothing outside the guest makes decisions here.
func (c *client) read(ctx context.Context, code string) (message, error) {
	t := time.NewTimer(stepLimit)
	defer t.Stop()
	select {
	case m, ok := <-c.lines:
		if !ok {
			return m, fail("app_server_closed", nil)
		}
		if m.Method != "" && present(m.ID) {
			return m, fail("unexpected_server_request", nil)
		}
		return m, nil
	case <-t.C:
		return message{}, fail(code, nil)
	case <-ctx.Done():
		return message{}, fail(code, ctx.Err())
	}
}

func (c *client) call(ctx context.Context, method string, params, result any) error {
	c.nextID++
	id := strconv.Itoa(c.nextID)
	code := strings.NewReplacer("/", "_").Replace(method)
	if err := c.send(map[string]any{"id": c.nextID, "method": method, "params": params}); err != nil {
		return err
	}
	for {
		m, err := c.read(ctx, code+"_timeout")
		if err != nil {
			return err
		}
		if m.Method != "" {
			c.held = append(c.held, m)
			continue
		}
		if string(m.ID) != id {
			return fail("response_id_mismatch", nil)
		}
		if present(m.Error) {
			return fail(code+"_rejected", errors.New(string(m.Error)))
		}
		if result != nil {
			if err := json.Unmarshal(m.Result, result); err != nil {
				return fail(code+"_shape", err)
			}
		}
		return nil
	}
}

type outcome struct {
	status, streamed, final string
	deltas                  int
	results                 []toolResult
}

func (c *client) turn(ctx context.Context, thread, text string, interrupt bool) (outcome, error) {
	var got outcome
	var started struct{ Turn struct{ ID string } }
	err := c.call(ctx, "turn/start", map[string]any{
		"threadId": thread,
		"input":    []any{map[string]any{"type": "text", "text": text}},
	}, &started)
	if err != nil {
		return got, err
	}
	turn := started.Turn.ID
	if turn == "" {
		return got, fail("turn_start_shape", nil)
	}
	for {
		var m message
		if len(c.held) > 0 {
			m, c.held = c.held[0], c.held[1:]
		} else if m, err = c.read(ctx, "turn_timeout"); err != nil {
			return got, err
		}
		var p struct {
			TurnID, Delta string
			Item          item
			Turn          struct{ ID, Status string }
		}
		switch m.Method {
		case "item/agentMessage/delta", "item/completed", "item/started", "turn/completed":
			if err := json.Unmarshal(m.Params, &p); err != nil {
				return got, fail("notification_shape", err)
			}
		default:
			continue
		}
		if m.Method == "turn/completed" {
			if p.Turn.ID != turn {
				continue
			}
			got.status = p.Turn.Status
			return got, nil
		}
		if p.TurnID != turn {
			continue
		}
		switch m.Method {
		case "item/agentMessage/delta":
			got.deltas++
			got.streamed += p.Delta
			if interrupt && got.deltas == 1 {
				if err := c.call(ctx, "turn/interrupt", map[string]any{"threadId": thread, "turnId": turn}, nil); err != nil {
					return got, err
				}
			}
		case "item/started", "item/completed":
			switch p.Item.Type {
			case "userMessage", "agentMessage", "reasoning":
			case "mcpToolCall":
				if p.Item.Server != "phone" || p.Item.Tool != toolName {
					return got, fail("unexpected_mcp_call", nil)
				}
			default: // commandExecution, fileChange, webSearch, ...
				return got, fail("unexpected_item_type", nil)
			}
			if m.Method == "item/started" {
				continue
			}
			if p.Item.Type == "agentMessage" {
				got.final = p.Item.Text
			}
			if p.Item.Type == "mcpToolCall" {
				if p.Item.Status != "completed" || present(p.Item.Error) || p.Item.Result.text() == "" {
					return got, fail("phone_status_failed", nil)
				}
				got.results = append(got.results, p.Item.Result)
			}
		}
	}
}

func (c *client) wait() error {
	c.waited.Do(func() { c.waitE = c.cmd.Wait() })
	return c.waitE
}

// close ends the app-server by closing its input and requires a clean exit.
func (c *client) close() error {
	c.in.Close()
	timer := time.AfterFunc(15*time.Second, func() { syscall.Kill(-c.cmd.Process.Pid, syscall.SIGKILL) })
	defer timer.Stop()
	for range c.lines { // drain until EOF, as Wait closes the pipe
	}
	if err := c.wait(); err != nil {
		return fail("app_server_exit", err)
	}
	return nil
}

func (c *client) kill() {
	if c.cmd.ProcessState != nil {
		return
	}
	c.in.Close()
	syscall.Kill(-c.cmd.Process.Pid, syscall.SIGKILL)
	go func() {
		for range c.lines {
		}
	}()
	c.wait()
}

// ---- Scripted Responses API server ----

// model answers exactly four requests in a fixed order: call the tool, stream
// the digest of its result, stream forever, then stream the digest again.
type model struct {
	mu       sync.Mutex
	step     int
	output   string // function_call_output text exactly as Codex sent it
	digest   string
	problem  error
	hungUp   chan struct{}
	hungOnce sync.Once
	debug    io.Writer
}

func newModel(debug io.Writer) *model {
	return &model{hungUp: make(chan struct{}), debug: debug}
}

func (m *model) serve() (string, func(), error) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", nil, err
	}
	s := &http.Server{Handler: m, ReadHeaderTimeout: 10 * time.Second}
	go s.Serve(l)
	return "http://" + l.Addr().String() + "/v1", func() { s.Close() }, nil
}

func (m *model) err() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.problem
}

func (m *model) finish() (int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.problem == nil && m.step != 4 {
		return m.step, fail("fixture_request_count", nil)
	}
	return m.step, m.problem
}

func (m *model) reject(w http.ResponseWriter, code string) {
	m.mu.Lock()
	if m.problem == nil {
		m.problem = fail(code, nil)
	}
	m.mu.Unlock()
	http.Error(w, "offline fixture rejected the request", http.StatusBadRequest)
}

type inputItem struct {
	Type, Role, Name, Namespace string
	CallID                      string `json:"call_id"`
	Content                     json.RawMessage
	Output                      json.RawMessage
}

type toolSpec struct {
	Type, Name string
	Tools      []toolSpec
}

func (m *model) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" || r.Header.Get("Chatgpt-Account-Id") != "" {
		m.reject(w, "credential_header_present")
		return
	}
	if r.Method != http.MethodPost || r.URL.Path != "/v1/responses" {
		fmt.Fprintln(m.debug, "unexpected request", r.Method, r.URL.Path)
		m.reject(w, "fixture_unexpected_route")
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 8<<20))
	if err != nil {
		m.reject(w, "fixture_body")
		return
	}
	fmt.Fprintf(m.debug, "model request %s\n", body)
	var req struct {
		Model  string
		Stream bool
		Input  []inputItem
		Tools  []toolSpec
	}
	if err := json.Unmarshal(body, &req); err != nil || req.Model != modelName || !req.Stream {
		m.reject(w, "fixture_request_shape")
		return
	}
	namespace, found, code := inspectTools(req.Tools)
	if code != "" {
		m.reject(w, code)
		return
	}
	if !found {
		m.reject(w, "phone_status_not_offered")
		return
	}

	m.mu.Lock()
	step := m.step
	m.step++
	m.mu.Unlock()
	output, answered := toolOutput(req.Input)
	// Every later request must carry the earlier conversation, not just its own text.
	need := [][]string{{askStatus}, {askStatus}, {askStatus, askHang}, {askStatus, askHang, askResume}}
	if step >= len(need) {
		m.reject(w, "fixture_extra_request")
		return
	}
	for _, text := range need[step] {
		if !hasMessage(req.Input, "user", text) {
			m.reject(w, "fixture_history_missing")
			return
		}
	}
	if answered != (step > 0) {
		m.reject(w, "fixture_tool_output_order")
		return
	}
	m.mu.Lock()
	if step == 1 {
		m.output, m.digest = output, sum(resultText(output))
	}
	same, digest := m.output == output, m.digest
	m.mu.Unlock()
	if !same {
		m.reject(w, "fixture_tool_output_changed")
		return
	}
	if step > 1 && !hasMessage(req.Input, "assistant", digestLead+digest) {
		m.reject(w, "fixture_answer_missing")
		return
	}

	s := &stream{w: w, id: "resp_offline_" + strconv.Itoa(step)}
	w.Header().Set("Content-Type", "text/event-stream")
	s.event("response.created", map[string]any{"response": map[string]any{"id": s.id}})
	switch step {
	case 0:
		call := map[string]any{"type": "function_call", "id": "fc_offline", "call_id": callID, "name": toolName, "arguments": "{}"}
		if namespace != "" {
			call["namespace"] = namespace
		}
		s.event("response.output_item.done", map[string]any{"output_index": 0, "item": call})
		s.completed()
	case 1:
		s.message(digestLead + digest)
	case 2:
		s.open()
		for {
			s.delta(hangText)
			select {
			case <-r.Context().Done():
				m.hungOnce.Do(func() { close(m.hungUp) })
				return
			case <-time.After(100 * time.Millisecond):
			}
		}
	case 3:
		s.message(resumeLead + digest)
	}
}

// inspectTools finds phone_status as Codex offered it and refuses any tool that
// could run commands or edit files.
func inspectTools(tools []toolSpec) (namespace string, found bool, code string) {
	for _, t := range tools {
		if t.Type == "namespace" {
			for _, inner := range t.Tools {
				if inner.Name == toolName && t.Name == "mcp__phone" {
					namespace, found = t.Name, true
				}
			}
		}
		switch t.Name {
		case "shell", "shell_command", "local_shell", "exec", "exec_command", "write_stdin", "apply_patch":
			return "", false, "shell_tool_offered"
		}
		if t.Type == "local_shell" || t.Type == "web_search" {
			return "", false, "hosted_tool_offered"
		}
	}
	return namespace, found, ""
}

func toolOutput(items []inputItem) (string, bool) {
	for _, it := range items {
		if it.Type == "function_call_output" && it.CallID == callID {
			return contentText(it.Output), true
		}
	}
	return "", false
}

func hasMessage(items []inputItem, role, text string) bool {
	for _, it := range items {
		if it.Type == "message" && it.Role == role && contentText(it.Content) == text {
			return true
		}
	}
	return false
}

// contentText accepts either a plain string or a list of text parts.
func contentText(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var parts []content
	json.Unmarshal(raw, &parts)
	for _, p := range parts {
		s += p.Text
	}
	return s
}

// resultText removes the timing header Codex puts before an MCP result.
func resultText(output string) string {
	if strings.HasPrefix(output, "Wall time: ") {
		if _, rest, ok := strings.Cut(output, "\nOutput:"); ok {
			return strings.TrimPrefix(rest, "\n")
		}
	}
	return output
}

func (r toolResult) text() string {
	var s string
	for _, part := range r.Content {
		if part.Type == "text" {
			s += part.Text
		}
	}
	return s
}

// checkToolResult confirms that what reached the model is what Codex reported
// from the MCP server: its text, or its structured content when it sent any.
func (m *model) checkToolResult(got toolResult) (string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	sent := resultText(m.output)
	if sent != got.text() && !(present(got.StructuredContent) && sameJSON([]byte(sent), got.StructuredContent)) {
		return "", fail("tool_result_mismatch", nil)
	}
	return m.digest, nil
}

func sameJSON(a, b []byte) bool {
	var x, y any
	return json.Unmarshal(a, &x) == nil && json.Unmarshal(b, &y) == nil && reflect.DeepEqual(x, y)
}

type stream struct {
	w    http.ResponseWriter
	id   string
	text strings.Builder
	seq  int
}

func (s *stream) event(kind string, fields map[string]any) {
	fields["type"], fields["sequence_number"] = kind, s.seq
	s.seq++
	b, _ := json.Marshal(fields)
	var buf bytes.Buffer
	fmt.Fprintf(&buf, "event: %s\ndata: %s\n\n", kind, b)
	s.w.Write(buf.Bytes())
	s.w.(http.Flusher).Flush()
}

func (s *stream) item() map[string]any {
	parts := []any{}
	if s.text.Len() > 0 {
		parts = append(parts, map[string]any{"type": "output_text", "text": s.text.String(), "annotations": []any{}})
	}
	return map[string]any{"type": "message", "id": "msg_" + s.id, "role": "assistant", "content": parts}
}

func (s *stream) open() {
	s.event("response.output_item.added", map[string]any{"output_index": 0, "item": s.item()})
}

func (s *stream) delta(text string) {
	s.text.WriteString(text)
	s.event("response.output_text.delta", map[string]any{
		"output_index": 0, "content_index": 0, "item_id": "msg_" + s.id, "delta": text,
	})
}

func (s *stream) message(text string) {
	s.open()
	for len(text) > 0 {
		n := min(16, len(text))
		s.delta(text[:n])
		text = text[n:]
	}
	s.event("response.output_item.done", map[string]any{"output_index": 0, "item": s.item()})
	s.completed()
}

func (s *stream) completed() {
	s.event("response.completed", map[string]any{"response": map[string]any{
		"id":    s.id,
		"usage": map[string]any{"input_tokens": 1, "output_tokens": 1, "total_tokens": 2},
	}})
}
