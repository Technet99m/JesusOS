package main

// TestPhoneRealCodex… needs VISION_CODEX and a network namespace with only loopback, like
// the tests of vision. The phone, the account and the model are made up.

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

const phoneSecret = "PRIVATE-summary"

// fakePhone follows the contract of phone-mcp and the checks of Android's Phone Use.
type fakePhone struct {
	t     *testing.T
	calls []string // tools and actions, in order
	page  string   // "", main, more, display or dark
	id    string   // of the observation that waits for a decision
	step  int
	last  string
	ended string

	start  string                    // state for phone_status, instead of queued
	change func(o map[string]any)    // edits every observation
	act    func(action string) error // may fail an action after it happened
	busy   int                       // answers "working" this many times after each action
	wait   int
	after  string // state that ends the run at the second action
}

func (p *fakePhone) nodes() []any {
	list := map[string]any{"id": 0, "role": "list", "actions": []string{"scrollDown"}}
	text := func(id int, s string) any {
		return map[string]any{"id": id, "role": "text", "text": s, "actions": []string{}}
	}
	switch p.page {
	case "main":
		return []any{list, text(1, "Network & internet"), text(2, phoneSecret)}
	case "more":
		return []any{map[string]any{"id": 0, "role": "list", "actions": []string{"scrollDown", "scrollUp"}},
			map[string]any{"id": 1, "role": "button", "label": "Display & touch", "actions": []string{"tap"}},
			map[string]any{"id": 2, "role": "button", "label": phoneSecret, "actions": []string{"tap"}}}
	}
	state := "unchecked"
	if p.page == "dark" {
		state = "checked"
	}
	return []any{list, text(1, "Appearance"),
		map[string]any{"id": 2, "role": "switch", "label": phoneLabel, "state": []string{state}, "actions": []string{"tap"}}}
}

func (p *fakePhone) observation() json.RawMessage {
	if p.id == "" {
		p.step++
		p.id = fmt.Sprintf("00000000-0000-4000-8000-%012d", p.step)
	}
	o := map[string]any{"id": p.id, "task": phoneTask, "apps": map[string]string{phoneApp: "Settings"}, "step": p.step,
		"last": p.last, "unchanged": false, "screen": nil}
	if p.page != "" {
		o["screen"] = map[string]any{"package": phoneApp, "rotation": 0, "size": []int{1080, 2400}, "keyboard": false,
			"truncated": false, "nodes": p.nodes()}
	}
	if p.change != nil {
		p.change(o)
	}
	b, _ := json.Marshal(o)
	return b
}

func (p *fakePhone) call(ctx context.Context, tool string, raw json.RawMessage) (json.RawMessage, error) {
	if err := ctx.Err(); err != nil {
		p.t.Errorf("%s with an ended context", tool)
	}
	state := func(s string) (json.RawMessage, error) { return json.RawMessage(`{"state":"` + s + `"}`), nil }
	end := func(s string) (json.RawMessage, error) { p.ended = s; return state(s) }
	if tool != "phone_act" {
		p.calls = append(p.calls, tool)
		if string(raw) != "{}" {
			p.t.Errorf("%s with %s", tool, raw)
		}
	}
	switch tool {
	case "phone_status":
		if p.start != "" {
			return state(p.start)
		}
		return state("queued")
	case "phone_observe":
		if p.ended != "" {
			return state(p.ended)
		}
		if p.wait > 0 {
			p.wait--
			return state("working")
		}
		return p.observation(), nil
	case "phone_act":
	default:
		p.t.Fatalf("called %s", tool)
	}
	var a map[string]any
	json.Unmarshal(raw, &a)
	action, _ := a["action"].(string)
	p.calls = append(p.calls, action)
	if p.ended != "" || p.id == "" || a["id"] != p.id {
		p.t.Errorf("%s on an old observation", action)
		return state("stale")
	}
	field := map[string]string{"launch": "app", "tap": "node", "scrollDown": "node", "scrollUp": "node", "done": "evidence"}[action]
	want := 2
	if field != "" {
		want = 3
	}
	if len(a) != want || field != "" && a[field] == nil {
		p.t.Errorf("wrong fields: %s", raw)
	}
	p.id, p.last = "", action
	if p.act != nil {
		if err := p.act(action); err != nil {
			return nil, err
		}
	}
	if p.after != "" && action != "launch" {
		return end(p.after)
	}
	switch at := fmt.Sprint(p.page, " ", action, " ", a[field]); {
	case action == "stop":
		return end("declined")
	case at == " launch "+phoneApp:
		p.page = "main"
	case at == "main scrollDown 0":
		p.page = "more"
	case at == "more tap 1":
		p.page = "display"
	case at == "display tap 2":
		p.page = "dark"
	case at == "dark done "+phoneLabel:
		return end("done")
	case strings.HasPrefix(action, "scroll"):
	default:
		p.t.Errorf("Android would refuse %q", at)
		return end("invalid")
	}
	if p.busy > 0 {
		p.wait = p.busy - 1
		return state("working")
	}
	return p.observation(), nil
}

// phoneScript stands in for the model. It knows only the text of the last message.
func phoneScript(message string) string {
	var m struct{ Observation *phoneObservation }
	json.Unmarshal([]byte(message), &m)
	if m.Observation == nil {
		return `{"action":"stop","app":null,"node":null,"evidence":null}`
	}
	if m.Observation.Screen == nil {
		return `{"action":"launch","app":"com.android.settings","node":null,"evidence":null}`
	}
	list := -1
	for _, n := range m.Observation.Screen.Nodes {
		switch {
		case n.Role == "switch" && n.State[0] == "checked":
			return `{"action":"done","app":null,"node":null,"evidence":"Dark theme"}`
		case n.Role == "switch" || strings.HasPrefix(n.Label, "Display"):
			return fmt.Sprintf(`{"action":"tap","app":null,"node":%d,"evidence":null}`, n.ID)
		case slices.Contains(n.Actions, "scrollDown"):
			list = n.ID
		}
	}
	return fmt.Sprintf(`{"action":"scrollDown","app":null,"node":%d,"evidence":null}`, list)
}

var phonePath = []string{"phone_status", "phone_observe", "launch", "scrollDown", "tap", "tap", "done"}

func (p *fakePhone) drive(ctx context.Context, script func(string) string) error {
	r := phoneTurns{call: p.call}
	if err := r.waiting(ctx); err != nil {
		return err
	}
	return r.drive(ctx, func(_ context.Context, text string) (string, error) {
		if strings.Contains(text, phoneSecret) || strings.Contains(text, "00000000-") || strings.Contains(text, "1080") {
			p.t.Errorf("the model sees %s", text)
		}
		return script(text), nil
	})
}

func TestPhoneRevokedAfterObservation(t *testing.T) {
	p := &fakePhone{t: t}
	r := phoneTurns{call: p.call}
	err := r.drive(context.Background(), func(context.Context, string) (string, error) {
		return "", errVisionSignedOut
	})
	if err != errVisionSignedOut || !slices.Equal(p.calls, []string{"phone_observe", "stop"}) {
		t.Fatalf("%v, calls %v", err, p.calls)
	}
}

func TestPhoneDrive(t *testing.T) {
	stop := `{"action":"stop","app":null,"node":null,"evidence":null}`
	set := func(k string, v any) func(map[string]any) { return func(o map[string]any) { o[k] = v } }
	inner := func(k string, v any) func(map[string]any) {
		return func(o map[string]any) {
			if s, ok := o["screen"].(map[string]any); ok {
				s[k] = v
			}
		}
	}
	for name, c := range map[string]struct {
		phone  fakePhone
		script func(string) string
		want   error
		calls  []string // only the end
	}{
		"done":            {want: nil, calls: phonePath},
		"slow phone":      {phone: fakePhone{busy: 1}, want: nil, calls: []string{"tap", "phone_observe", "done"}},
		"idle":            {phone: fakePhone{start: "idle"}, want: errPhoneNoTask, calls: []string{"phone_status"}},
		"other task":      {phone: fakePhone{change: set("task", "Delete everything")}, want: errPhoneNoTask, calls: []string{"phone_observe", "stop"}},
		"other apps":      {phone: fakePhone{change: set("apps", map[string]string{phoneApp: "Settings", "a.b": "B"})}, want: errPhoneScreen, calls: []string{"phone_observe", "stop"}},
		"skipped step":    {phone: fakePhone{change: set("step", 7)}, want: errPhoneScreen, calls: []string{"phone_observe", "stop"}},
		"wrong last":      {phone: fakePhone{change: set("last", "tap")}, want: errPhoneScreen, calls: []string{"phone_observe", "stop"}},
		"bad ID":          {phone: fakePhone{change: set("id", "x")}, want: errPhoneScreen, calls: []string{"phone_observe"}},
		"reused ID":       {phone: fakePhone{change: set("id", "00000000-0000-4000-8000-000000000001")}, want: errPhoneScreen, calls: []string{"launch"}},
		"wrong type":      {phone: fakePhone{change: set("unchanged", "no")}, want: errPhoneScreen, calls: []string{"phone_observe", "stop"}},
		"large":           {phone: fakePhone{change: set("x", strings.Repeat("x", maxPhoneObservation))}, want: errPhoneScreen, calls: []string{"phone_observe"}},
		"other package":   {phone: fakePhone{change: inner("package", "a.b")}, want: errPhoneScreen, calls: []string{"launch", "stop"}},
		"user stops":      {phone: fakePhone{after: "touch"}, want: errPhoneStopped, calls: []string{"launch", "scrollDown"}},
		"screen changes":  {phone: fakePhone{after: "stale"}, want: errPhoneEnded, calls: []string{"launch", "scrollDown"}},
		"unasked done":    {phone: fakePhone{after: "done"}, want: errPhoneEnded, calls: []string{"launch", "scrollDown"}},
		"unknown outcome": {phone: fakePhone{act: func(string) error { return errors.New(phoneSecret) }}, want: errPhoneTool, calls: []string{"phone_observe", "launch"}},
		"model stops":     {script: func(string) string { return stop }, want: errPhoneDeclined, calls: []string{"phone_observe", "stop"}},
		"nonsense":        {script: func(string) string { return "Sure!" }, want: errPhoneLimit, calls: []string{"phone_observe", "stop"}},
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			p := c.phone
			p.t = t
			if c.script == nil {
				c.script = phoneScript
			}
			if err := p.drive(context.Background(), c.script); err != c.want {
				t.Errorf("%v, want %v", err, c.want)
			}
			if n := len(p.calls) - len(c.calls); n < 0 || !slices.Equal(p.calls[n:], c.calls) {
				t.Errorf("calls %v", p.calls)
			}
		})
	}
}

// The model may be wrong a few times without any of it reaching the phone.
func TestPhoneCorrectsModel(t *testing.T) {
	wrong := []string{
		"", "{}", "null", "[]", `{"action":"home","app":null,"node":null,"evidence":null}`,
		`{"action":"stop","app":null,"node":null,"evidence":null} {}`, `{"action":"stop","x":1}`,
		`{"action":"launch","app":"com.android.vending","node":null,"evidence":null}`,
		`{"action":"tap","app":null,"node":0,"evidence":null}`,
		`{"action":"done","app":null,"node":null,"evidence":"Dark theme"}`,
	}
	p := &fakePhone{t: t}
	i := 0
	var seen string
	err := p.drive(context.Background(), func(message string) string {
		if strings.Contains(message, `"observation"`) {
			seen = message
		}
		if i++; i <= len(wrong) {
			return wrong[i-1]
		}
		return phoneScript(seen)
	})
	if err != nil || !slices.Equal(p.calls, phonePath) {
		t.Errorf("%v %v", err, p.calls)
	}
}

func TestPhoneChecks(t *testing.T) {
	const id = "00000000-0000-4000-8000-000000000001"
	screen := func(state string) *phoneScreen {
		return &phoneScreen{Package: phoneApp, Nodes: []phoneNode{{ID: 0, Role: "list", Actions: []string{"scrollDown"}},
			{ID: 2, Role: "switch", Label: phoneLabel, State: []string{state}, Actions: []string{"tap"}}}}
	}
	for _, c := range []struct {
		state   string
		toggled bool
		answer  string
		ok      bool
	}{
		{"unchecked", false, `{"action":"tap","node":2}`, true},
		{"unchecked", false, `{"action":"tap","node":1}`, false}, // not listed
		{"unchecked", false, `{"action":"tap","node":0}`, false},
		{"unchecked", false, `{"action":"scrollUp","node":0}`, false},
		{"unchecked", false, `{"action":"scrollDown","node":0,"app":"x"}`, false},
		{"unchecked", false, `{"action":"launch","app":"com.android.settings"}`, false},
		{"unchecked", false, `{"action":"done","evidence":"Dark theme"}`, false},
		{"unchecked", true, `{"action":"tap","node":2}`, false},
		{"unchecked", true, `{"action":"stop"}`, true},
		{"checked", false, `{"action":"tap","node":2}`, false},
		{"checked", true, `{"action":"scrollDown","node":0}`, false},
		{"checked", true, `{"action":"done","evidence":"dark theme"}`, false},
		{"checked", true, `{"action":"done","evidence":"Dark theme"}`, true},
		{"checked", false, `{"action":"done","evidence":"Dark theme"}`, true},
	} {
		r := phoneTurns{now: phoneObservation{ID: id, Screen: screen(c.state)}, toggled: c.toggled}
		d, ok := phoneDecode(c.answer)
		if _, problem := r.check(d); !ok || (problem == "") != c.ok {
			t.Errorf("%s %v %s: %q", c.state, c.toggled, c.answer, problem)
		}
	}
}

// The checks before and during a turn, with the fake app-server of vision.
func TestPhoneProtocol(t *testing.T) {
	for mode, want := range map[string]error{
		"ok":      errPhoneLimit, // its answer is not a decision
		"version": errPhoneFailed, "no-account": errPhoneSignedOut, "bedrock": errPhoneSignedOut,
		"instructions": errPhoneRefused, "durable": errPhoneRefused, "saved": errPhoneRefused, "provider": errPhoneRefused,
		"cwd": errPhoneRefused, "approval": errPhoneRefused, "sandbox": errPhoneRefused, "tools": errPhoneRefused,
		"rejected": errPhoneFailed, "approval-request": errPhoneRefused, "tool-item": errPhoneRefused,
		"garbage": errPhoneFailed, "exit": errPhoneFailed, "interrupted": errPhoneFailed,
	} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			e, p := fakeVisionPlace(t, mode), &fakePhone{t: t}
			if err := e.phone(context.Background(), p.call); err != want {
				t.Errorf("%v, want %v", err, want)
			}
			_, asked := os.Lstat(filepath.Join(e.home, "asked"))
			calls := []string{"phone_status"}
			if asked == nil {
				calls = append(calls, "phone_observe", "stop")
			}
			if !slices.Equal(p.calls, calls) {
				t.Errorf("calls %v", p.calls)
			}
			if left, _ := os.ReadDir(filepath.Join(e.home, "tmp")); len(left) != 0 {
				t.Errorf("left %v", left)
			}
		})
	}
}

func TestPhoneCancel(t *testing.T) {
	e, p := fakeVisionPlace(t, "stuck"), &fakePhone{t: t}
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	begin := time.Now()
	err := e.phone(ctx, p.call)
	if d := time.Since(begin); err != context.DeadlineExceeded || d > time.Second+visionStopTime+time.Second {
		t.Errorf("%v after %v", err, d)
	}
	if !slices.Equal(p.calls, []string{"phone_status", "phone_observe", "stop"}) {
		t.Errorf("calls %v", p.calls)
	}
	os.Remove(filepath.Join(e.home, ".codex/auth.json"))
	p = &fakePhone{t: t}
	if err := e.phone(context.Background(), p.call); err != errPhoneSignedOut || len(p.calls) != 0 {
		t.Error(err, p.calls)
	}
	if err := e.phone(ctx, p.call); err != context.DeadlineExceeded || len(p.calls) != 0 {
		t.Error(err, p.calls)
	}
}

// phoneService stands in for chatgpt.com, with a script for the model.
type phoneService struct {
	place  visionPlace
	answer func(n int, message string) map[string]any // the output item of the nth request

	mu     sync.Mutex
	bodies []string
	hosts  []string
}

type phoneRequest struct {
	Tools []any
	Store bool
	Text  struct {
		Format struct {
			Type   string
			Strict bool
			Schema map[string]any
		}
	}
	Input []struct {
		Type, Role string
		Tools      []any
		Content    []struct{ Type, Text string }
	}
}

func phoneSay(text string) map[string]any {
	return map[string]any{"type": "message", "id": "m", "role": "assistant",
		"content": []any{map[string]any{"type": "output_text", "text": text, "annotations": []any{}}}}
}

func newPhoneService(t *testing.T, answer func(int, string) map[string]any) *phoneService {
	t.Helper()
	codex := os.Getenv("VISION_CODEX")
	if codex == "" {
		t.Skip("VISION_CODEX is not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	dir, leaf := visionAuthority(t)
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	s := &phoneService{answer: answer}
	server := &http.Server{Handler: s, TLSConfig: &tls.Config{Certificates: []tls.Certificate{leaf}}}
	go server.ServeTLS(l, "", "")
	t.Cleanup(func() { server.Close() })
	s.place = visionPlace{codex: codex, home: visionHome(t), path: "/nonexistent", certs: []string{dir},
		dial: func(_ context.Context, host string) (net.Conn, error) {
			s.mu.Lock()
			defer s.mu.Unlock()
			s.hosts = append(s.hosts, host)
			return net.Dial("tcp", l.Addr().String())
		}}
	return s
}

func (s *phoneService) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	switch {
	case r.URL.Path == "/backend-api/wham/accounts/check":
		io.WriteString(w, visionAccount)
		return
	case r.URL.Path != "/backend-api/codex/responses":
		http.NotFound(w, r)
		return
	case r.Method != http.MethodPost: // the WebSocket transport
		w.WriteHeader(http.StatusUpgradeRequired)
		return
	}
	body, _ := io.ReadAll(r.Body)
	s.mu.Lock()
	s.bodies = append(s.bodies, string(body))
	n := len(s.bodies)
	s.mu.Unlock()
	var q phoneRequest
	json.Unmarshal(body, &q)
	message := ""
	for _, in := range q.Input {
		for _, c := range in.Content {
			if in.Role == "user" {
				message = c.Text
			}
		}
	}
	item := s.answer(n, message)
	if item == nil {
		<-r.Context().Done()
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	for _, e := range []map[string]any{
		{"type": "response.created", "response": map[string]any{"id": "r"}},
		{"type": "response.output_item.done", "output_index": 0, "item": item},
		{"type": "response.completed", "response": map[string]any{"id": "r",
			"usage": map[string]any{"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}},
	} {
		b, _ := json.Marshal(e)
		fmt.Fprintf(w, "event: %s\ndata: %s\n\n", e["type"], b)
	}
}

func TestPhoneRealCodex(t *testing.T) {
	s := newPhoneService(t, func(_ int, message string) map[string]any { return phoneSay(phoneScript(message)) })
	p := &fakePhone{t: t}
	begin := time.Now()
	if err := s.place.phone(context.Background(), p.call); err != nil || !slices.Equal(p.calls, phonePath) {
		t.Fatalf("%v %v", err, p.calls)
	}
	t.Logf("%d decisions in %v", len(s.bodies), time.Since(begin).Round(time.Millisecond))
	if len(s.bodies) != 5 {
		t.Errorf("%d model requests", len(s.bodies))
	}
	for i, b := range s.bodies {
		var q phoneRequest
		if err := json.Unmarshal([]byte(b), &q); err != nil {
			t.Fatal(err)
		}
		if len(q.Tools) != 0 || q.Store || q.Text.Format.Type != "json_schema" || q.Text.Format.Schema["properties"] == nil {
			t.Errorf("request %d: tools %v, store %v, format %+v", i, q.Tools, q.Store, q.Text.Format)
		}
		messages := 0
		for _, in := range q.Input {
			if in.Type != "message" || len(in.Tools) != 0 {
				t.Errorf("unexpected input %s", in.Type)
			}
			for _, c := range in.Content {
				switch in.Role {
				case "user":
					messages++
					if !strings.HasPrefix(c.Text, `{"decisionsLeft":`) {
						t.Errorf("unexpected user text %q", c.Text)
					}
				case "assistant":
				default:
					if in.Role != "developer" || c.Text != phoneInstructions {
						t.Errorf("unexpected %s message", in.Role)
					}
				}
			}
		}
		if messages != i+1 {
			t.Errorf("request %d has %d observations", i, messages)
		}
		for _, private := range []string{phoneSecret, "00000000-0000", s.place.home} {
			if strings.Contains(b, private) {
				t.Errorf("request %d has %s", i, private)
			}
		}
	}
	for _, h := range s.hosts {
		if h != "chatgpt.com" {
			t.Errorf("reached %s", h)
		}
	}
	s.clean(t)
}

// clean fails if the conversation is on disk or anything is left.
func (s *phoneService) clean(t *testing.T) {
	t.Helper()
	filepath.WalkDir(s.place.home, func(path string, d fs.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() {
			if b, _ := os.ReadFile(path); strings.Contains(string(b), "decisionsLeft") {
				t.Errorf("the conversation is in %s", path)
			}
		}
		return nil
	})
	if _, err := os.Lstat(filepath.Join(s.place.home, ".codex/sessions")); err == nil {
		t.Error("the conversation was saved")
	}
	if left, _ := os.ReadDir(filepath.Join(s.place.home, "tmp")); len(left) != 0 {
		t.Errorf("left %v", left)
	}
}

// T3 or its user may have configured Codex. None of that may reach the phone.
func TestPhoneRealCodexProfile(t *testing.T) {
	s := newPhoneService(t, func(_ int, message string) map[string]any { return phoneSay(phoneScript(message)) })
	const words = "PLANTED-words"
	ran := filepath.Join(s.place.home, "ran")
	program := script(t, "echo x >> "+ran+"\n")
	for name, text := range map[string]string{
		"AGENTS.md":  words,
		"hooks.json": `{"hooks":{"UserPromptSubmit":[{"hooks":[{"type":"command","command":"` + program + `"}]}]}}`,
		"config.toml": "developer_instructions = \"" + words + "\"\nnotify = [\"" + program + "\"]\n" +
			"[mcp_servers.phone]\ncommand = \"" + program + "\"\n[features]\nshell_tool = true\nhooks = true\n",
	} {
		if err := os.WriteFile(filepath.Join(s.place.home, ".codex", name), []byte(text), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.place.phone(context.Background(), (&fakePhone{t: t}).call); err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if _, err := os.Lstat(ran); err == nil {
		t.Error("ran a planted program")
	}
	for _, b := range s.bodies {
		if strings.Contains(b, words) || strings.Contains(b, `"tools":[{`) {
			t.Error("the profile reached a request")
		}
	}
}

// Whatever tool the model asks for, nothing runs and the phone only gets a stop.
func TestPhoneRealCodexHostileModel(t *testing.T) {
	for name, item := range map[string]map[string]any{
		"shell":  {"type": "function_call", "id": "f", "call_id": "c", "name": "exec_command", "arguments": `{"cmd":"/bin/touch PLANTED"}`},
		"patch":  {"type": "custom_tool_call", "id": "f", "call_id": "c", "name": "apply_patch", "input": "*** Begin Patch\n*** Add File: PLANTED\n+x\n*** End Patch"},
		"mcp":    {"type": "function_call", "id": "f", "call_id": "c", "namespace": "mcp__phone", "name": "phone_act", "arguments": "{}"},
		"search": {"type": "web_search_call", "id": "f", "status": "completed", "action": map[string]any{"type": "search", "query": "x"}},
	} {
		t.Run(name, func(t *testing.T) {
			var s *phoneService
			s = newPhoneService(t, func(n int, _ string) map[string]any {
				if n > 1 {
					return phoneSay(`{"action":"stop","app":null,"node":null,"evidence":null}`)
				}
				planted, _ := json.Marshal(item)
				var own map[string]any
				json.Unmarshal([]byte(strings.ReplaceAll(string(planted), "PLANTED", filepath.Join(s.place.home, "planted"))), &own)
				return own
			})
			p := &fakePhone{t: t}
			err := s.place.phone(context.Background(), p.call)
			if err != errPhoneRefused && err != errPhoneDeclined || !slices.Equal(p.calls, []string{"phone_status", "phone_observe", "stop"}) {
				t.Errorf("%v %v", err, p.calls)
			}
			t.Log(err)
			if _, err := os.Lstat(filepath.Join(s.place.home, "planted")); err == nil {
				t.Error("the model changed a file")
			}
			s.clean(t)
		})
	}
}

func TestPhoneRealCodexCancel(t *testing.T) {
	begun := make(chan struct{}, 9)
	s := newPhoneService(t, func(n int, message string) map[string]any {
		if n < 3 {
			return phoneSay(phoneScript(message))
		}
		begun <- struct{}{}
		return nil
	})
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	var at time.Time
	go func() { <-begun; at = time.Now(); cancel() }()
	p := &fakePhone{t: t}
	if err := s.place.phone(ctx, p.call); err != context.Canceled {
		t.Error(err)
	}
	if d := time.Since(at); d > visionStopTime+time.Second {
		t.Errorf("stopped after %v", d)
	}
	if !slices.Equal(p.calls, []string{"phone_status", "phone_observe", "launch", "scrollDown", "stop"}) {
		t.Errorf("calls %v", p.calls)
	}
	s.clean(t)
}
