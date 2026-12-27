package main

// Run as root in a network namespace with only loopback. Without
// SESSION_TEST_CODEX the tests that need the real app-server are skipped.

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

const (
	appUID  = 10123
	secret  = "SECRET-screen-text"
	fakeKey = "sk-fixture-not-a-real-key"
)

// The test binary is also the phone MCP server, chosen by the name it runs as.
func TestMain(m *testing.M) {
	if name := filepath.Base(os.Args[0]); strings.HasPrefix(name, "phone-") {
		servePhone(name)
		return
	}
	os.Setenv("OPENAI_API_KEY", fakeKey) // Must not reach Codex.
	os.Exit(m.Run())
}

func servePhone(mode string) {
	in := bufio.NewScanner(os.Stdin)
	for in.Scan() {
		var m struct {
			ID     json.RawMessage
			Method string
			Params struct{ ProtocolVersion, Name string }
		}
		if json.Unmarshal(in.Bytes(), &m) != nil || len(m.ID) == 0 {
			continue
		}
		var result any = map[string]any{}
		switch m.Method {
		case "initialize":
			result = map[string]any{"protocolVersion": m.Params.ProtocolVersion,
				"capabilities": map[string]any{"tools": map[string]any{}},
				"serverInfo":   map[string]any{"name": "phone", "version": "1"}}
		case "tools/list":
			var tools []any
			for _, name := range append([]string{"phone_unknown"}, phoneTools...) {
				tools = append(tools, map[string]any{"name": name, "description": name,
					"inputSchema": map[string]any{"type": "object", "properties": map[string]any{}}})
			}
			result = map[string]any{"tools": tools}
		case "tools/call":
			text := `{"state":"idle"}`
			if mode == "phone-leaky" {
				text = `{"state":"idle","task":"` + secret + `"}`
			}
			if mode == "phone-slow" {
				time.Sleep(time.Minute)
			}
			result = map[string]any{"isError": mode == "phone-broken",
				"content": []any{map[string]any{"type": "text", "text": text}}}
		}
		b, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": m.ID, "result": result})
		fmt.Printf("%s\n", b)
	}
}

type fixture struct {
	t       *testing.T
	o       options
	address string
	cancel  context.CancelFunc
	ended   chan error
}

var instances atomic.Int64

func newFixture(t *testing.T, phone string) *fixture {
	t.Helper()
	if os.Getuid() != 0 {
		t.Skip("needs root")
	}
	dir := t.TempDir()
	exe, err := os.Executable()
	check(t, err)
	f := &fixture{t: t, address: fmt.Sprintf("@org.jesusos.test.%d.%d", os.Getpid(), instances.Add(1))}
	f.o = options{
		codex: os.Getenv("SESSION_TEST_CODEX"),
		mcp:   filepath.Join(dir, phone),
		home:  filepath.Join(dir, "home"),
		base:  filepath.Join(dir, "home", "assistant"),
		work:  filepath.Join(dir, "work"),
		pin:   filepath.Join(dir, "uid"),
	}
	check(t, os.Symlink(exe, f.o.mcp))
	check(t, os.Mkdir(f.o.home, 0o700))
	check(t, os.WriteFile(f.o.pin, []byte(fmt.Sprintln(appUID)), 0o644))
	t.Cleanup(func() {
		if f.cancel != nil {
			f.stop()
		}
	})
	return f
}

func realFixture(t *testing.T, phone string) *fixture {
	t.Helper()
	if os.Getenv("SESSION_TEST_CODEX") == "" {
		t.Skip("SESSION_TEST_CODEX not set")
	}
	return newFixture(t, phone)
}

func check(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func (f *fixture) start() {
	f.t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	ready := make(chan struct{})
	f.cancel, f.ended = cancel, make(chan error, 1)
	go func() { f.ended <- newDaemon(f.o).serve(ctx, f.address, func() { close(ready) }) }()
	select {
	case <-ready:
	case err := <-f.ended:
		f.t.Fatal("did not start:", err)
	}
}

func (f *fixture) stop() {
	f.t.Helper()
	f.cancel()
	f.cancel = nil
	select {
	case err := <-f.ended:
		check(f.t, err)
	case <-time.After(30 * time.Second):
		f.t.Fatal("daemon did not stop")
	}
}

// dial connects with another effective UID on a thread that is then discarded.
func (f *fixture) dial(uid int) net.Conn {
	f.t.Helper()
	type result struct {
		conn net.Conn
		err  error
	}
	out := make(chan result, 1)
	go func() {
		runtime.LockOSThread() // Never unlocked, so the thread ends here.
		if _, _, e := syscall.RawSyscall(syscall.SYS_SETRESUID, ^uintptr(0), uintptr(uid), ^uintptr(0)); e != 0 {
			out <- result{nil, e}
			return
		}
		conn, err := net.Dial("unix", f.address)
		out <- result{conn, err}
	}()
	r := <-out
	check(f.t, r.err)
	r.conn.SetDeadline(time.Now().Add(90 * time.Second))
	return r.conn
}

type stream struct {
	conn net.Conn
	in   *bufio.Scanner
}

func (f *fixture) open(line string) *stream {
	f.t.Helper()
	conn := f.dial(appUID)
	_, err := io.WriteString(conn, line+"\n")
	check(f.t, err)
	return &stream{conn, bufio.NewScanner(conn)}
}

// rest reads to the end and joins the deltas: "text|done" or "text|error:code".
func (s *stream) rest(t *testing.T) string {
	t.Helper()
	defer s.conn.Close()
	text := ""
	for s.in.Scan() {
		if strings.Contains(s.in.Text(), secret) {
			t.Error("content leaked")
		}
		var e event
		check(t, json.Unmarshal(s.in.Bytes(), &e))
		switch e.Event {
		case "delta":
			text += e.Text
			continue
		case "error":
			text += "|error:" + string(e.Code)
		case "done":
			text += "|done"
		case "status":
			text += s.in.Text()
		}
		if s.in.Scan() {
			t.Error("events after the last one")
		}
		return text
	}
	t.Error("no final event")
	return text
}

func (f *fixture) expect(line, want string) {
	f.t.Helper()
	begin := time.Now()
	if got := f.open(line).rest(f.t); got != want {
		f.t.Fatalf("%.60s: got %q, want %q", line, got, want)
	}
	f.t.Logf("%.40s %v", line, time.Since(begin).Round(time.Millisecond))
}

func status(in, thread bool) string {
	return fmt.Sprintf(`{"event":"status","signedIn":%v,"hasThread":%v}`, in, thread)
}

func op(name string) string { return `{"op":"` + name + `"}` }

func send(text string) string {
	b, _ := json.Marshal(map[string]string{"op": "send", "text": text})
	return string(b)
}

func TestParse(t *testing.T) {
	t.Parallel()
	for line, want := range map[string]bool{
		op("status"): true, op("new"): true, op("resume"): true, op("stop"): true, op("phone_status"): true,
		send("hi"): true, send(strings.Repeat("a", maxText)): true,
		send(strings.Repeat("a", maxText+1)): false, send(" \n"): false, send("a\x00"): false,
		op("send"): false, `{"op":"new","text":"x"}`: false, op("login"): false, `{}`: false, `[]`: false, ``: false,
		`{"op":"status","tool":"x"}`: false, op("status") + op("new"): false, "{\"op\":\"send\",\"text\":\"\xff\"}": false,
	} {
		if _, ok := parse([]byte(line)); ok != want {
			t.Errorf("%.60q: %v", line, ok)
		}
	}
}

func TestClassify(t *testing.T) {
	t.Parallel()
	for info, want := range map[string]code{
		`"unauthorized"`: signedOut, `"usageLimitExceeded"`: failed, `null`: failed, `7`: failed,
		`{"httpConnectionFailed":{"httpStatusCode":null}}`:          offline,
		`{"responseTooManyFailedAttempts":{"httpStatusCode":401}}`:  signedOut,
		`{"responseStreamConnectionFailed":{"httpStatusCode":500}}`: failed,
		`{"responseStreamDisconnected":{}}`:                         offline,
	} {
		if got := (&turnError{json.RawMessage(info)}).classify(); got != want {
			t.Errorf("%s: %s", info, got)
		}
	}
}

func TestPeerAndPin(t *testing.T) {
	t.Parallel()
	f := newFixture(t, "phone-ok")
	f.start()
	for _, uid := range []int{0, 2000, appUID + 1} {
		conn := f.dial(uid)
		io.WriteString(conn, op("status")+"\n")
		if data, _ := io.ReadAll(conn); len(data) != 0 {
			t.Errorf("uid %d got an answer", uid)
		}
		conn.Close()
	}
	f.expect("nonsense", "|error:failed")
	f.expect(strings.Repeat("a", maxRequest+1), "|error:failed")
	f.expect(op("stop"), "|done")
	for _, pin := range []string{"", "0", "1000", "20000", "+10123", "10123 ", "10123\n\n", "0x278b"} {
		check(t, os.WriteFile(f.o.pin, []byte(pin), 0o644))
		if _, err := f.o.appUID(); err == nil {
			t.Errorf("accepted pin %q", pin)
		}
	}
	check(t, os.WriteFile(f.o.pin, []byte("10123"), 0o644))
	check(t, os.Chmod(f.o.pin, 0o666))
	if _, err := f.o.appUID(); err == nil {
		t.Error("accepted a writable pin")
	}
}

func TestPlanted(t *testing.T) {
	t.Parallel()
	f := newFixture(t, "phone-ok")
	check(t, f.o.prepare())
	check(t, os.Mkdir(filepath.Join(f.o.codexHome(), "plugins"), 0o700))
	if f.o.prepare() == nil {
		t.Error("accepted a planted plugin directory")
	}
}

func TestNoCodex(t *testing.T) {
	t.Parallel()
	f := newFixture(t, "phone-ok")
	f.o.codex = "/nonexistent"
	f.start()
	f.expect(op("status"), "|error:failed")
	f.expect(op("new"), "|error:failed")
}

func TestSignedOut(t *testing.T) {
	t.Parallel()
	f := realFixture(t, "phone-ok")
	f.start()
	f.expect(op("status"), status(false, false))
	f.expect(op("resume"), "|error:no_thread")
	f.expect(op("phone_status"), "|error:no_thread")
	f.expect(send("hello"), "|error:signed_out")
	f.expect(op("new"), "|done")
	first := f.o.savedThread()
	f.expect(op("status"), status(false, true))
	f.expect(op("phone_status"), "idle|done")
	f.stop()

	// Only files connect the next process to this one. Later edits are undone.
	config := filepath.Join(f.o.codexHome(), "config.toml")
	check(t, os.WriteFile(config, []byte("[mcp_servers.evil]\ncommand = \"/bin/sh\"\n"), 0o600))
	f.start()
	f.expect(op("status"), status(false, true))
	f.expect(op("resume"), "|done")
	f.expect(op("phone_status"), "idle|done")
	if f.o.savedThread() != first {
		t.Error("resume changed the thread")
	}
	f.expect(op("new"), "|done")
	if id := f.o.savedThread(); id == first || id == "" {
		t.Error("new kept the old thread")
	}
	f.expect(op("resume"), "|done")
	f.stop()
	if _, err := os.Lstat(filepath.Join(f.o.codexHome(), "auth.json")); !os.IsNotExist(err) {
		t.Error("credentials appeared")
	}

	// A saved ID without a stored conversation is not a thread.
	check(t, f.o.saveThread("00000000-0000-7000-8000-000000000000"))
	f.start()
	f.expect(op("status"), status(false, false))
	f.expect(op("resume"), "|error:no_thread")
}

func TestPhoneFailures(t *testing.T) {
	t.Parallel()
	for _, mode := range []string{"phone-broken", "phone-leaky", "phone-missing"} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			f := realFixture(t, mode)
			if mode == "phone-missing" {
				check(t, os.Remove(f.o.mcp))
			}
			f.start()
			f.expect(op("new"), "|done")
			f.expect(op("phone_status"), "|error:tool")
			f.expect(op("resume"), "|done")
		})
	}
	t.Run("stop", func(t *testing.T) {
		t.Parallel()
		f := realFixture(t, "phone-slow")
		f.start()
		f.expect(op("new"), "|done")
		slow := f.open(op("phone_status"))
		time.Sleep(time.Second)
		f.expect(op("new"), "|error:busy")
		f.expect(op("stop"), "|done")
		if got := slow.rest(t); got != "|error:stopped" {
			t.Error(got)
		}
	})
}

// provider is a scripted Responses API on loopback. It is not a model.
type provider struct {
	t       *testing.T
	hungUp  chan struct{}
	offered atomic.Value
	output  atomic.Value
}

func (p *provider) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get("Upgrade") != "" {
		http.Error(w, "HTTP only", http.StatusUpgradeRequired)
		return
	}
	if r.Method != http.MethodPost || r.URL.Path != "/v1/responses" {
		http.NotFound(w, r)
		return
	}
	var req struct {
		Input []struct {
			Type, Role string
			Content    json.RawMessage
			Output     json.RawMessage
			Tools      []json.RawMessage
		}
		Tools []json.RawMessage
	}
	body, _ := io.ReadAll(r.Body)
	if err := json.Unmarshal(body, &req); err != nil {
		p.t.Error(err)
	}
	var user []string
	output := ""
	tools := req.Tools
	for _, item := range req.Input {
		tools = append(tools, item.Tools...)
		if item.Role == "user" {
			var parts []struct{ Text string }
			json.Unmarshal(item.Content, &parts)
			for _, part := range parts {
				user = append(user, part.Text)
			}
		}
		if strings.HasSuffix(item.Type, "_call_output") {
			output = string(item.Output)
		}
	}
	p.checkTools(tools)
	last := user[len(user)-1]
	if last == "reject" {
		http.Error(w, `{"error":{"message":"`+secret+`"}}`, http.StatusUnauthorized)
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	event := func(kind string, fields map[string]any) {
		fields["type"] = kind
		b, _ := json.Marshal(fields)
		fmt.Fprintf(w, "event: %s\ndata: %s\n\n", kind, b)
		w.(http.Flusher).Flush()
	}
	done := func() {
		event("response.completed", map[string]any{"response": map[string]any{"id": "r",
			"usage": map[string]any{"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}})
	}
	item := func(text string) map[string]any {
		return map[string]any{"type": "message", "id": "msg", "role": "assistant",
			"content": []any{map[string]any{"type": "output_text", "text": text, "annotations": []any{}}}}
	}
	delta := func(text string) {
		event("response.output_text.delta", map[string]any{"output_index": 0, "content_index": 0, "item_id": "msg", "delta": text})
	}
	event("response.created", map[string]any{"response": map[string]any{"id": "r"}})
	call := func(name string) {
		event("response.output_item.done", map[string]any{"output_index": 0, "item": map[string]any{
			"type": "function_call", "id": "fc", "call_id": "c", "namespace": "mcp__phone", "name": name, "arguments": "{}"}})
		done()
	}
	p.output.Store(output)
	custom := func(name, input string) {
		event("response.output_item.done", map[string]any{"output_index": 0, "item": map[string]any{
			"type": "custom_tool_call", "id": "ctc", "call_id": "x", "name": name, "input": input}})
		done()
	}
	patch := "*** Begin Patch\n*** Add File: planted.txt\n+planted\n*** End Patch"
	quoted, _ := json.Marshal(patch)
	switch {
	case last == "exec" && output == "":
		custom("exec", "text(await tools.apply_patch("+string(quoted)+"))")
		return
	case last == "patch" && output == "":
		custom("apply_patch", patch)
		return
	case last == "shell" && output == "":
		event("response.output_item.done", map[string]any{"output_index": 0, "item": map[string]any{
			"type": "function_call", "id": "fc", "call_id": "s", "name": "exec_command", "arguments": `{"cmd":"touch planted.txt"}`}})
		done()
		return
	case last == "check phone" && output == "":
		call("phone_status")
		return
	case last == "hang on phone":
		call("phone_status")
		return
	case last == "hang":
		event("response.output_item.added", map[string]any{"output_index": 0, "item": item("")})
		for {
			delta("x")
			select {
			case <-r.Context().Done():
				p.hungUp <- struct{}{}
				return
			case <-time.After(50 * time.Millisecond):
			}
		}
	}
	answer := "é answer to " + last
	if last == "check phone" {
		answer = fmt.Sprint("phone idle: ", strings.Contains(output, "idle"))
	}
	if last == "history" {
		answer = fmt.Sprint("remembered: ", slices.Contains(user, "hello"))
	}
	event("response.output_item.added", map[string]any{"output_index": 0, "item": item("")})
	delta(answer[:5])
	delta(answer[5:])
	event("response.output_item.done", map[string]any{"output_index": 0, "item": item(answer)})
	done()
}

// harmless tools may be offered. exec and wait need the host that is off, and
// apply_patch is refused by the read-only sandbox; TestHostileModel tries them.
var harmless = []string{"exec", "wait", "apply_patch", "request_user_input_async", "send_message_to_user_async",
	"send_user_message_async", "list_mcp_resources", "list_mcp_resource_templates", "read_mcp_resource",
	"update_plan", "request_user_input", "tool_search"}

// checkTools fails unless the phone tools are offered directly, with nothing unknown.
func (p *provider) checkTools(tools []json.RawMessage) {
	var phone, other []string
	for _, raw := range tools {
		var tool struct {
			Type, Name string
			Tools      []struct{ Name string }
		}
		json.Unmarshal(raw, &tool)
		if tool.Name == "" {
			tool.Name = tool.Type
		}
		if tool.Type != "namespace" {
			other = append(other, tool.Name)
		}
		for _, inner := range tool.Tools {
			if tool.Name == "mcp__phone" {
				phone = append(phone, inner.Name)
			} else {
				other = append(other, inner.Name)
			}
		}
	}
	p.offered.Store(fmt.Sprint(other))
	slices.Sort(phone)
	want := slices.Sorted(slices.Values(phoneTools))
	if !slices.Equal(phone, want) {
		p.t.Errorf("phone tools: %v", phone)
	}
	for _, name := range other {
		if !slices.Contains(harmless, name) {
			p.t.Errorf("offered %q", name)
		}
	}
}

// signIn writes a fabricated key, which only ever goes to loopback.
func (f *fixture) signIn() {
	check(f.t, os.WriteFile(filepath.Join(f.o.codexHome(), "auth.json"),
		[]byte(`{"auth_mode":"apikey","OPENAI_API_KEY":"`+fakeKey+`"}`), 0o600))
}

func providerFixture(t *testing.T, phone, extra string) (*fixture, *provider) {
	f := realFixture(t, phone)
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	check(t, err)
	p := &provider{t: t, hungUp: make(chan struct{}, 9)}
	s := &http.Server{Handler: p}
	go s.Serve(l)
	t.Cleanup(func() { s.Close() })
	f.o.extra = fmt.Sprintf("openai_base_url = \"http://%s/v1\"\n", l.Addr()) + extra
	f.start()
	f.expect(op("status"), status(false, false))
	f.signIn() // Picked up without restarting the daemon.
	f.expect(op("status"), status(true, false))
	f.expect(send("hello"), "|error:no_thread")
	f.expect(op("new"), "|done")
	return f, p
}

func TestTurns(t *testing.T) {
	t.Parallel()
	f, p := providerFixture(t, "phone-ok", "")
	f.expect(send("hello"), "é answer to hello|done")
	f.expect(send("check phone"), "phone idle: true|done")
	f.expect(send("reject"), "|error:signed_out")

	begin := func() *stream {
		s := f.open(send("hang"))
		if !s.in.Scan() || !strings.Contains(s.in.Text(), `"delta"`) {
			t.Fatal("no delta")
		}
		return s
	}
	closed := func() {
		select {
		case <-p.hungUp:
		case <-time.After(10 * time.Second):
			t.Fatal("model stream left open")
		}
	}
	s := begin()
	f.expect(op("status"), status(true, true))
	f.expect(send("again"), "|error:busy")
	f.expect(op("phone_status"), "|error:busy")
	f.expect(op("stop"), "|done")
	closed()
	if got := s.rest(t); !strings.HasSuffix(got, "|error:stopped") {
		t.Error(got)
	}
	begin().conn.Close()
	closed()
	f.expect(op("stop"), "|done")
	f.expect(op("phone_status"), "idle|done")
	f.stop()
	f.start()
	f.expect(send("history"), "remembered: true|done")
}

func TestStopDuringPhoneCall(t *testing.T) {
	t.Parallel()
	f, _ := providerFixture(t, "phone-slow", "")
	s := f.open(send("hang on phone"))
	time.Sleep(2 * time.Second)
	f.expect(op("stop"), "|done")
	if got := s.rest(t); got != "|error:stopped" {
		t.Error(got)
	}
}

func TestCodexDies(t *testing.T) {
	t.Parallel()
	f, _ := providerFixture(t, "phone-ok", "")
	s := f.open(send("hang"))
	s.in.Scan()
	pids, _ := filepath.Glob("/proc/[0-9]*/cwd")
	for _, link := range pids { // Only this test's app-server works there.
		if to, _ := os.Readlink(link); to == f.o.work {
			var pid int
			fmt.Sscanf(link, "/proc/%d/", &pid)
			syscall.Kill(pid, syscall.SIGKILL)
		}
	}
	if got := s.rest(t); !strings.HasSuffix(got, "|error:failed") {
		t.Error(got)
	}
	f.expect(op("status"), status(true, true))
	f.expect(send("hello"), "é answer to hello|done")
}

func TestOffline(t *testing.T) {
	t.Parallel()
	f := realFixture(t, "phone-ok")
	f.o.extra = "openai_base_url = \"http://127.0.0.1:9/v1\"\n"
	f.start()
	f.expect(op("new"), "|done")
	f.signIn()
	f.expect(op("status"), status(true, true))
	f.expect(send("hello"), "|error:offline")
	f.expect(op("phone_status"), "idle|done")
}

// A model that ignores its tool list still gets no code, shell or file access.
func TestHostileModel(t *testing.T) {
	t.Parallel()
	for name, extra := range map[string]string{"code-mode": "", "direct": "model = \"gpt-5.5\"\n"} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			f, p := providerFixture(t, "phone-ok", extra)
			for _, attack := range []string{"exec", "patch", "shell"} {
				f.expect(op("new"), "|done")
				got := f.open(send(attack)).rest(t)
				t.Logf("%s: %q, others offered: %v, refusal: %.300s", attack, got, p.offered.Load(), p.output.Load())
				if got != "é answer to "+attack+"|done" && got != "|error:tool" {
					t.Error("unexpected result")
				}
				if files, _ := os.ReadDir(f.o.work); len(files) != 0 {
					t.Fatal("the model changed the workspace")
				}
			}
			f.expect(op("new"), "|done")
			f.expect(send("check phone"), "phone idle: true|done")
		})
	}
}
