package main

// Run (offline, private network namespace, real Codex):
//   go test -c -o probe.test probe.go probe_test.go
//   PROBE_TEST_CODEX=/path/to/codex unshare -n ./probe.test -test.v
// Without PROBE_TEST_CODEX the tests that need the real binary are skipped.

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"
)

const secret = "SECRET-sk-test-https://example.invalid/token"

func TestMain(m *testing.M) {
	if len(os.Args) > 1 && os.Args[1] == "stub-mcp" {
		stubMCP(os.Args[2], os.Args[3])
		return
	}
	os.Setenv("OPENAI_API_KEY", secret) // must not reach the server
	os.Exit(m.Run())
}

// stubMCP is a minimal stdio MCP server that logs each tool call to a file.
func stubMCP(log, mode string) {
	if mode == "slow" {
		time.Sleep(1500 * time.Millisecond)
	}
	s := bufio.NewScanner(os.Stdin)
	for s.Scan() {
		var m struct {
			ID     json.RawMessage
			Method string
			Params struct {
				ProtocolVersion string
				Name            string
			}
		}
		if json.Unmarshal(s.Bytes(), &m) != nil || len(m.ID) == 0 {
			continue
		}
		var r any = map[string]any{}
		switch m.Method {
		case "initialize":
			r = map[string]any{"protocolVersion": m.Params.ProtocolVersion,
				"capabilities": map[string]any{"tools": map[string]any{}},
				"serverInfo":   map[string]any{"name": "phone", "version": "1"}}
		case "tools/list":
			r = map[string]any{"tools": []any{map[string]any{"name": "phone_status",
				"description": "status", "inputSchema": map[string]any{"type": "object", "properties": map[string]any{}}}}}
		case "tools/call":
			f, _ := os.OpenFile(log, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
			fmt.Fprintln(f, m.Params.Name)
			f.Close()
			payload := `{"state":"idle"}`
			if mode == "bad" || mode == "error" {
				payload = secret
			}
			r = map[string]any{"isError": mode == "error",
				"content": []any{map[string]any{"type": "text", "text": payload}}}
		}
		b, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": m.ID, "result": r})
		fmt.Printf("%s\n", b)
	}
}

type fixture struct{ codex, home, work, log string }

func newFixture(t *testing.T, codex string) fixture {
	d := t.TempDir()
	f := fixture{codex, filepath.Join(d, "home", ".codex"), filepath.Join(d, "work"), filepath.Join(d, "calls")}
	if err := os.MkdirAll(f.home, 0o700); err != nil {
		t.Fatal(err)
	}
	return f
}

func (f fixture) configureMCP(t *testing.T, mode string) {
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	c := fmt.Sprintf("[mcp_servers.phone]\ncommand = %q\nargs = [\"stub-mcp\", %q, %q]\n", exe, f.log, mode)
	if err := os.WriteFile(filepath.Join(f.home, "config.toml"), []byte(c), 0o600); err != nil {
		t.Fatal(err)
	}
}

func (f fixture) run(t *testing.T, args ...string) (int, string) {
	var out bytes.Buffer
	code := run(append([]string{"--codex", f.codex, "--codex-home", f.home, "--work", f.work}, args...), &out)
	safeOutput(t, out.String())
	t.Logf("\n%s", out.String())
	return code, out.String()
}

var safeLine = regexp.MustCompile(`^(stage=[a-z_]+ status=(ok|failed reason=[a-z_]+) ms=\d+|auth=signed_(in|out)|result=(ok|failed) stages_passed=\d+ ms=\d+)$`)

func safeOutput(t *testing.T, s string) {
	t.Helper()
	for _, l := range strings.Split(strings.TrimSpace(s), "\n") {
		if !safeLine.MatchString(l) {
			t.Errorf("unsafe output line %q", l)
		}
	}
}

func realCodex(t *testing.T) string {
	p := os.Getenv("PROBE_TEST_CODEX")
	if p == "" {
		t.Skip("PROBE_TEST_CODEX not set")
	}
	return p
}

func TestRealThreads(t *testing.T) {
	t.Parallel()
	f := newFixture(t, realCodex(t))
	for range 2 { // a second run must work on existing state
		code, out := f.run(t)
		if code != 0 || !strings.Contains(out, "auth=signed_out\n") || !strings.Contains(out, "result=ok stages_passed=15 ") {
			t.Fatalf("exit %d", code)
		}
	}
	files, _ := filepath.Glob(f.home + "/sessions/*/*/*/*.jsonl")
	if len(files) != 4 {
		t.Fatalf("%d rollouts, want 4", len(files))
	}
}

// An existing sign-in is reported, not hidden by the offline provider.
func TestRealSignedIn(t *testing.T) {
	t.Parallel()
	f := newFixture(t, realCodex(t))
	if err := os.WriteFile(filepath.Join(f.home, "auth.json"), []byte(`{"OPENAI_API_KEY":"sk-fake"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if code, out := f.run(t); code != 0 || !strings.Contains(out, "auth=signed_in\n") {
		t.Fatalf("exit %d", code)
	}
}

func TestRealMCP(t *testing.T) {
	t.Parallel()
	codex := realCodex(t)
	for _, mode := range []string{"ok", "slow"} {
		t.Run(mode, func(t *testing.T) {
			f := newFixture(t, codex)
			f.configureMCP(t, mode)
			if code, _ := f.run(t, "--mcp"); code != 0 {
				t.Fatalf("exit %d", code)
			}
			// The calls must really have reached the MCP process.
			if b, _ := os.ReadFile(f.log); string(b) != "phone_status\nphone_status\n" {
				t.Fatalf("calls = %q", b)
			}
		})
	}
	t.Run("unexpected phone result", func(t *testing.T) {
		f := newFixture(t, codex)
		f.configureMCP(t, "bad")
		if code, _ := f.run(t, "--mcp"); code != 1 {
			t.Fatal("invalid result accepted")
		}
	})
	t.Run("tool error", func(t *testing.T) {
		f := newFixture(t, codex)
		f.configureMCP(t, "error")
		if code, out := f.run(t, "--mcp"); code != 1 || !strings.Contains(out, "stage=mcp_phone_status status=failed reason=tool_error") {
			t.Fatalf("exit %d", code)
		}
	})
	t.Run("not configured", func(t *testing.T) {
		if code, out := newFixture(t, codex).run(t, "--mcp"); code != 1 || !strings.Contains(out, "stage=mcp_phone_status status=failed reason=rpc_error") {
			t.Fatalf("exit %d", code)
		}
	})
}

// Misbehaving servers must fail with a fixed reason and leak nothing.
func TestBadServers(t *testing.T) {
	for name, tc := range map[string]struct{ script, reason string }{
		"error":   {`read l; echo '{"id":1,"error":{"code":1,"message":"` + secret + `"}}'; cat >/dev/null`, "rpc_error"},
		"garbage": {`echo "` + secret + `"; cat >/dev/null`, "bad_response"},
		"closed":  {`echo "` + secret + `" >&2; read l`, "server_closed"},
		"hang":    {`while :; do sleep 1; done`, "timeout"},
		"version": {`read l; echo '{"id":1,"result":{"userAgent":"x/9.9.9 (y)","codexHome":"/"}}'; cat >/dev/null`, "version_mismatch"},
		"asks": {`read l; echo '{"id":"q","method":"account/chatgptAuthTokens/refresh","params":{}}'; read r
case "$r" in *-32601*) echo '{"id":1,"error":{"code":1}}';; esac; cat >/dev/null`, "rpc_error"},
	} {
		t.Run(name, func(t *testing.T) {
			p := filepath.Join(t.TempDir(), "codex")
			if err := os.WriteFile(p, []byte("#!/bin/sh\n"+tc.script+"\n"), 0o700); err != nil {
				t.Fatal(err)
			}
			code, out := newFixture(t, p).run(t, "--timeout", "1s")
			if code != 1 || !strings.Contains(out, "stage=initialize status=failed reason="+tc.reason+" ") {
				t.Fatalf("exit %d", code)
			}
		})
	}
	t.Run("missing", func(t *testing.T) {
		if code, out := newFixture(t, "/nonexistent/codex").run(t); code != 1 || !strings.Contains(out, "reason=spawn_failed") {
			t.Fatalf("exit %d", code)
		}
	})
}

func TestStorageMismatch(t *testing.T) {
	d := t.TempDir()
	o := options{codexHome: d}
	id := "01a2b66d-ce02-7210-8d70-032092c47af2"
	p := filepath.Join(d, "sessions", "r.jsonl")
	os.MkdirAll(filepath.Dir(p), 0o700)
	os.WriteFile(p, []byte(fmt.Sprintf("{\"type\":\"session_meta\",\"payload\":{\"id\":%q,\"cwd\":%q}}\nmine\n", id, d)), 0o600)
	good := workspace{dir: d, thread: thread{ID: id, Path: p}, markers: []string{"mine"}}
	none := &workspace{markers: []string{"theirs"}}
	if err := good.verifyStorage(o, none); err != nil {
		t.Fatal(err)
	}
	wrongID, lost, outside := good, good, good
	wrongID.thread.ID = strings.Replace(id, "0", "1", 1)
	lost.markers = []string{"absent"}
	outside.thread.Path = filepath.Join(d, "r.jsonl")
	os.Link(p, outside.thread.Path)
	for name, w := range map[string]*workspace{"id": &wrongID, "marker": &lost, "outside": &outside} {
		if w.verifyStorage(o, none) != errStorage {
			t.Errorf("%s mismatch accepted", name)
		}
	}
	if good.verifyStorage(o, &workspace{markers: []string{"mine"}}) != errStorage {
		t.Error("cross-thread content accepted")
	}
}

func TestUsage(t *testing.T) {
	for _, args := range [][]string{{"--" + secret}, {secret}, {"--work", "relative"}} {
		var out bytes.Buffer
		if code := run(args, &out); code != 2 || strings.Contains(out.String(), "SECRET") {
			t.Errorf("exit %d, output %q", code, out.String())
		}
	}
}
