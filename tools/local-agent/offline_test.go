//go:build ignore

// Run: OFFLINE_TEST_CODEX=/path/to/codex go test offline.go offline_test.go
package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"
)

const (
	fakeMCP     = "fake-phone-mcp"
	fakeBadMCP  = "fake-failing-phone-mcp"
	fakeRichMCP = "fake-structured-phone-mcp"
	fakeSecret  = "fixture-battery-73-percent"
	codexEnvVar = "OFFLINE_TEST_CODEX"
	debugEnvVar = "OFFLINE_TEST_DEBUG"
)

// The test binary doubles as the phone MCP server when run through a symlink.
func TestMain(m *testing.M) {
	switch filepath.Base(os.Args[0]) {
	case fakeMCP:
		serveMCP(false, false)
	case fakeBadMCP:
		serveMCP(true, false)
	case fakeRichMCP:
		serveMCP(false, true)
	default:
		os.Exit(m.Run())
	}
}

func serveMCP(broken, structured bool) {
	in := bufio.NewScanner(os.Stdin)
	in.Buffer(nil, 1<<20)
	for in.Scan() {
		var req struct {
			ID     json.RawMessage
			Method string
			Params struct {
				ProtocolVersion string
				Name            string
				Arguments       map[string]any
			}
		}
		if json.Unmarshal(in.Bytes(), &req) != nil || len(req.ID) == 0 {
			continue
		}
		reply := map[string]any{"jsonrpc": "2.0", "id": req.ID}
		switch req.Method {
		case "initialize":
			reply["result"] = map[string]any{
				"protocolVersion": req.Params.ProtocolVersion,
				"capabilities":    map[string]any{"tools": map[string]any{}},
				"serverInfo":      map[string]any{"name": "fake-phone", "version": "1"},
			}
		case "tools/list":
			reply["result"] = map[string]any{"tools": []any{map[string]any{
				"name": toolName, "description": "Fixture phone status",
				"inputSchema": map[string]any{"type": "object", "properties": map[string]any{}, "additionalProperties": false},
			}}}
		case "tools/call":
			bad := broken || req.Params.Name != toolName || len(req.Params.Arguments) != 0
			result := map[string]any{"isError": bad, "content": []any{
				map[string]any{"type": "text", "text": fmt.Sprintf(`{"status":%q,"pid":%d}`, fakeSecret, os.Getpid())},
			}}
			if structured {
				result["structuredContent"] = map[string]any{"status": fakeSecret, "level": 73}
			}
			reply["result"] = result
		default:
			reply["error"] = map[string]any{"code": -32601, "message": "not found"}
		}
		b, _ := json.Marshal(reply)
		os.Stdout.Write(append(b, '\n'))
	}
}

func runFixture(t *testing.T, mcpName string) ([]evidence, string, options, error) {
	t.Helper()
	codex := os.Getenv(codexEnvVar)
	if codex == "" {
		t.Skip(codexEnvVar + " is not set")
	}
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	mcp := filepath.Join(root, mcpName)
	if err := os.Symlink(self, mcp); err != nil {
		t.Fatal(err)
	}
	o := options{codex: codex, mcp: mcp, home: filepath.Join(root, "home"), work: filepath.Join(root, "work")}
	if path := os.Getenv(debugEnvVar); path != "" {
		f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
		if err != nil {
			t.Fatal(err)
		}
		defer f.Close()
		o.debug = f
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	var out bytes.Buffer
	runErr := run(ctx, o, &out)
	var got []evidence
	for _, line := range strings.Split(strings.TrimSpace(out.String()), "\n") {
		var e evidence
		if err := json.Unmarshal([]byte(line), &e); err != nil {
			t.Fatalf("evidence is not JSON: %v", err)
		}
		got = append(got, e)
	}
	return got, out.String(), o, runErr
}

func TestGenuineCodexOffline(t *testing.T) {
	got, raw, o, err := runFixture(t, fakeMCP)
	if err != nil {
		t.Fatalf("proof failed: %v\n%s", err, raw)
	}
	want := []string{
		"codex_0_180_0", "mcp_binary", "empty_profile", "app_server_no_account",
		"mcp_phone_status_result", "turn_streamed", "turn_interrupted", "app_server_stopped",
		"thread_resumed", "resumed_turn_streamed", "fixture_requests", "done",
	}
	var stages []string
	for _, e := range got {
		if !e.OK {
			t.Errorf("stage %s not ok", e.Stage)
		}
		stages = append(stages, e.Stage)
	}
	if strings.Join(stages, " ") != strings.Join(want, " ") {
		t.Fatalf("stages = %v", stages)
	}
	uuid := regexp.MustCompile(`[0-9a-f]{8}-[0-9a-f]{4}-`)
	if strings.Contains(raw, fakeSecret) || strings.Contains(raw, o.home) || uuid.MatchString(raw) {
		t.Error("evidence contains raw output, a path, or an identifier")
	}
	t.Log("\n" + raw)
}

func TestStructuredPhoneResult(t *testing.T) {
	if _, raw, _, err := runFixture(t, fakeRichMCP); err != nil {
		t.Fatalf("proof failed: %v\n%s", err, raw)
	}
}

func TestFailingPhoneToolFailsProof(t *testing.T) {
	got, raw, _, err := runFixture(t, fakeBadMCP)
	if err == nil {
		t.Fatal("proof passed with a failing phone tool")
	}
	last := got[len(got)-1]
	if last.Stage != "failed" || last.OK || last.Code != "phone_status_failed" || strings.Contains(raw, fakeSecret) {
		t.Fatalf("unexpected evidence:\n%s", raw)
	}
}

func TestFixtureRejectsBadRequests(t *testing.T) {
	good := `{"model":"offline-fixture","stream":true,"input":[],"tools":[{"type":"namespace","name":"mcp__phone","tools":[{"type":"function","name":"phone_status"}]}]}`
	for _, c := range []struct{ name, method, path, auth, body, code string }{
		{"credential", "POST", "/v1/responses", "Bearer x", good, "credential_header_present"},
		{"route", "GET", "/v1/models", "", "", "fixture_unexpected_route"},
		{"shell", "POST", "/v1/responses", "", strings.Replace(good, `[{"type":"namespace"`, `[{"type":"function","name":"exec_command"},{"type":"namespace"`, 1), "shell_tool_offered"},
		{"no tool", "POST", "/v1/responses", "", `{"model":"offline-fixture","stream":true}`, "phone_status_not_offered"},
		{"no user text", "POST", "/v1/responses", "", good, "fixture_history_missing"},
	} {
		t.Run(c.name, func(t *testing.T) {
			m := newModel(&bytes.Buffer{})
			r := httptest.NewRequest(c.method, c.path, strings.NewReader(c.body))
			if c.auth != "" {
				r.Header.Set("Authorization", c.auth)
			}
			w := httptest.NewRecorder()
			m.ServeHTTP(w, r)
			if err := m.err(); w.Code != http.StatusBadRequest || err == nil || err.Error() != c.code {
				t.Fatalf("status %d, error %v, want %s", w.Code, err, c.code)
			}
		})
	}
}
