package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	peerKey  = "ee777b34-240b-4c04-9064-03a9396e5ac5"
	peerGood = "synthetic-grant.0123456789"
)

// A strict stand-in for T3's OAuth and MCP endpoints. change edits each answer.
type fakePeer struct {
	*httptest.Server
	sync.Mutex
	paths  []string
	tools  []map[string]any
	code   int
	sse    bool
	tool   any
	list   any // answers t3_project_list instead of tool
	failed bool
	offers []string // what the consent page allows
	given  string   // the access of the last decision
	change func(path string, answer map[string]any)
	auth   map[string]string
}

func newFakePeer(t *testing.T) (*fakePeer, *replyAPI) {
	f := &fakePeer{offers: []string{"read-only", "approval-required", "auto", "full-access"}, change: func(string, map[string]any) {}}
	f.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.Lock()
		defer f.Unlock()
		f.paths = append(f.paths, r.URL.Path)
		body, _ := io.ReadAll(r.Body)
		var in map[string]any
		json.Unmarshal(body, &in)
		wantAuth := map[string]string{"/oauth/mcp/approval": "Bearer owner", "/oauth/mcp/decision": "Bearer owner", "/.well-known/t3/environment": "Bearer owner", "/mcp": "Bearer " + peerGood}[r.URL.Path]
		if got := r.Header.Get("Authorization"); got != wantAuth {
			t.Errorf("wrong credential for %s", r.URL.Path)
		}
		if f.code != 0 {
			w.Header().Set("Location", "/elsewhere")
			w.WriteHeader(f.code)
			io.WriteString(w, "private detail")
			return
		}
		out := map[string]any{}
		switch r.URL.Path {
		case "/.well-known/t3/environment":
			out = map[string]any{"environmentId": "phone", "serverVersion": "0.1.18"}
		case "/oauth/mcp/register":
			w.WriteHeader(201)
			out["client_id"] = "client"
		case "/oauth/mcp/approval":
			for k, v := range in {
				f.auth[k] = v.(string)
			}
			out = map[string]any{"clientName": peerClient, "redirectHost": "127.0.0.1:39999", "environmentHost": r.Host, "csrfToken": "csrf", "oneClickAccess": f.offers}
		case "/oauth/mcp/decision":
			d := in["decision"].(map[string]any)
			f.given, _ = d["access"].(string)
			if !slices.Contains(f.offers, f.given) || d["csrfToken"] != "csrf" || d["_tag"] != "browser-session" {
				t.Error("wrong decision")
			}
			out["redirectTo"] = peerCallback + "?" + url.Values{"code": {"code"}, "state": {f.auth["state"]}, "iss": {f.URL}}.Encode()
		case "/oauth/mcp/token":
			q, _ := url.ParseQuery(string(body))
			sum := sha256.Sum256([]byte(q.Get("code_verifier")))
			if base64.RawURLEncoding.EncodeToString(sum[:]) != f.auth["code_challenge"] || f.auth["code_challenge_method"] != "S256" || q.Get("resource") != f.URL+"/mcp" || q.Get("code") != "code" {
				t.Error("wrong exchange")
			}
			scope := "orchestration:read orchestration:operate"
			if f.given == "full-access" {
				scope += " settings:write source-control:write"
			}
			out = map[string]any{"access_token": peerGood, "token_type": "Bearer", "scope": scope}
		case "/mcp":
			if in["method"] == "notifications/initialized" {
				w.WriteHeader(202)
				return
			}
			var result any = map[string]any{"protocolVersion": peerProtocol}
			if in["method"] == "initialize" {
				w.Header().Set("Mcp-Session-Id", "conversation")
			} else {
				if r.Header.Get("Mcp-Session-Id") != "conversation" {
					t.Error("lost conversation")
				}
				f.tools = append(f.tools, in["params"].(map[string]any))
				tool := f.tool
				if f.list != nil && in["params"].(map[string]any)["name"] == "t3_project_list" {
					tool = f.list
				}
				text, _ := json.Marshal(tool)
				result = map[string]any{"isError": f.failed, "content": []any{map[string]string{"type": "text", "text": string(text)}}}
			}
			out = map[string]any{"jsonrpc": "2.0", "id": in["id"], "result": result}
		default:
			t.Errorf("unexpected path %s", r.URL.Path)
		}
		f.change(r.URL.Path, out)
		data, _ := json.Marshal(out)
		if f.sse && r.URL.Path == "/mcp" {
			w.Header().Set("Content-Type", "text/event-stream")
			fmt.Fprintf(w, ": ping\n\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\nevent: message\r\ndata: %s\r\n\r\n", data)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.Write(data)
	}))
	f.auth = map[string]string{}
	t.Cleanup(f.Close)
	return f, &replyAPI{f.Client(), f.URL, "owner"}
}

func TestPeerMCPApproval(t *testing.T) {
	f, api := newFakePeer(t)
	grant, access, err := api.approveBridge(context.Background(), fullAccess)
	if err != nil || grant != peerGood || access != "full-access" || f.given != "full-access" {
		t.Fatal("no grant", access, err)
	}
	if want := []string{"/oauth/mcp/register", "/oauth/mcp/approval", "/oauth/mcp/decision", "/oauth/mcp/token"}; !slices.Equal(f.paths, want) {
		t.Fatal(f.paths)
	}
	redirect := func(edit func(url.Values)) func(map[string]any) {
		return func(m map[string]any) {
			u, _ := url.Parse(m["redirectTo"].(string))
			q := u.Query()
			edit(q)
			m["redirectTo"] = peerCallback + "?" + q.Encode()
		}
	}
	for name, c := range map[string]struct {
		path string
		edit func(map[string]any)
	}{
		"state":        {"/oauth/mcp/decision", redirect(func(q url.Values) { q.Set("state", "other") })},
		"second state": {"/oauth/mcp/decision", redirect(func(q url.Values) { q.Add("state", "other") })},
		"issuer":       {"/oauth/mcp/decision", redirect(func(q url.Values) { q.Set("iss", "http://elsewhere") })},
		"no code":      {"/oauth/mcp/decision", redirect(func(q url.Values) { q.Del("code") })},
		"denied":       {"/oauth/mcp/decision", redirect(func(q url.Values) { q.Set("error", "access_denied") })},
		"callback": {"/oauth/mcp/decision", func(m map[string]any) {
			m["redirectTo"] = strings.Replace(m["redirectTo"].(string), "127.0.0.1:39999", "127.0.0.1:39999@elsewhere", 1)
		}},
		"consent host":  {"/oauth/mcp/approval", func(m map[string]any) { m["environmentHost"] = "elsewhere" }},
		"not permitted": {"/oauth/mcp/approval", func(m map[string]any) { m["oneClickAccess"] = []string{"read-only"} }},
		"no csrf":       {"/oauth/mcp/approval", func(m map[string]any) { delete(m, "csrfToken") }},
		"wider scope":   {"/oauth/mcp/token", func(m map[string]any) { m["scope"] = m["scope"].(string) + " access:write" }},
		"less scope":    {"/oauth/mcp/token", func(m map[string]any) { m["scope"] = "orchestration:read orchestration:operate" }},
		"token type":    {"/oauth/mcp/token", func(m map[string]any) { m["token_type"] = "DPoP" }},
		"header break":  {"/oauth/mcp/token", func(m map[string]any) { m["access_token"] = "long-enough-token\r\nX: y" }},
	} {
		f, api := newFakePeer(t)
		f.change = func(path string, m map[string]any) {
			if path == c.path {
				c.edit(m)
			}
		}
		if g, _, err := api.approveBridge(context.Background(), fullAccess); g != "" || err != refused {
			t.Errorf("%s: accepted or wrong error %v", name, err)
		}
		if last := f.paths[len(f.paths)-1]; last != c.path {
			t.Errorf("%s: continued to %s", name, last)
		}
	}
}

// The grant never gets more than the link has or this T3 offers.
func TestPeerMCPApprovalStaysWithinTheLink(t *testing.T) {
	for _, c := range []struct {
		offers     []string
		link, want string
	}{
		{[]string{"read-only", "approval-required", "full-access"}, peerAccess, peerAccess},
		{[]string{"read-only", "approval-required", "auto"}, fullAccess, peerAccess},
	} {
		f, api := newFakePeer(t)
		f.offers = c.offers
		if grant, access, err := api.approveBridge(t.Context(), c.link); err != nil || grant != peerGood || access != c.want || f.given != c.want {
			t.Error(c.link, access, f.given, err)
		}
	}
}

// A link that allows less keeps its limit. Nothing but the new chat's mode changes.
func TestLinkedChatStartsWithinTheLink(t *testing.T) {
	type call struct{ Name, Mode, Key string }
	start := func(access string, denied int) (*daemon, *replyTarget, *cardRequest, []call, error) {
		f, api := newFakePeer(t)
		life, cancel := context.WithCancel(t.Context())
		t.Cleanup(cancel)
		d := &daemon{base: t.TempDir()}
		d.peers.route = &peerRoute{lifetime: life, cancel: cancel}
		d.peers.state = peerState{EnvironmentID: "studio", ProjectID: "p1", RouteID: "route", Grant: peerGood, Access: access,
			Threads: []peerThread{{"older", false}}}
		f.list = map[string]any{"projects": []any{map[string]any{"id": "p1"}}, "nextCursor": nil}
		f.tool = map[string]any{"threadId": "mcp:launch:ab", "projectId": "p1", "runId": "run:1"}
		f.change = func(path string, out map[string]any) {
			if path != "/mcp" || len(f.tools) == 0 || f.tools[len(f.tools)-1]["name"] != "t3_thread_launch" || denied == 0 {
				return
			}
			denied--
			text := `{"_tag":"OrchestratorMcpFailure","code":"runtime_mode_escalation_denied","message":"private detail"}`
			out["result"] = map[string]any{"isError": true, "content": []any{map[string]string{"type": "text", "text": text}}}
		}
		r := testCard()
		r.EnvironmentID, r.RouteID = "studio", "route"
		target := &replyTarget{api: api, env: "studio", peer: true, daemon: d}
		err := target.remote(t.Context(), &r)
		var calls []call
		for _, tool := range f.tools {
			args := tool["arguments"].(map[string]any)
			if tool["name"] != "t3_project_list" {
				mode, _ := args["runtimeMode"].(string)
				calls = append(calls, call{tool["name"].(string), mode, args["clientRequestId"].(string)})
			}
		}
		return d, target, &r, calls, err
	}
	launch := func(mode string) call { return call{"t3_thread_launch", mode, testCard().CommandID} }

	d, target, r, calls, err := start(fullAccess, 0)
	if err != nil || r.ThreadID != "mcp:launch:ab" || target.capped || !slices.Equal(calls, []call{launch("full-access")}) {
		t.Fatal(err, calls)
	}
	// A link from before, whose file has no access, is never raised.
	d, target, _, calls, err = start("", 0)
	if err != nil || !target.capped || !slices.Equal(calls, []call{launch("approval-required")}) || d.peers.state.mode() != peerAccess {
		t.Fatal(err, calls)
	}
	// The machine allows less than the user approved here. It started nothing, so ask for less once.
	d, target, _, calls, err = start(fullAccess, 1)
	if err != nil || !target.capped || !slices.Equal(calls, []call{launch("full-access"), launch("approval-required")}) {
		t.Fatal(err, calls)
	}
	var saved peerState
	data, _ := os.ReadFile(filepath.Join(d.base, "reply-link.json"))
	if json.Unmarshal(data, &saved) != nil || saved.Access != peerAccess || saved.thread("older") == nil || saved.thread("mcp:launch:ab") == nil {
		t.Fatal("the limit isn't saved")
	}
	// Not even that is allowed, as with a read-only link.
	if _, _, r, calls, err = start(fullAccess, 2); err != refused || r.ThreadID != "" || len(calls) != 2 {
		t.Fatal(err, calls)
	}
	if _, _, _, calls, err = start(peerAccess, 1); err != refused || len(calls) != 1 {
		t.Fatal(err, calls)
	}
}

func TestPeerStatusNamesTheAccess(t *testing.T) {
	d := &daemon{base: t.TempDir()}
	for _, c := range []struct {
		state peerState
		want  string
	}{
		{peerState{}, ""},
		{peerState{EnvironmentID: "studio"}, peerAccess},
		{peerState{EnvironmentID: "studio", Access: "auto"}, peerAccess},
		{peerState{EnvironmentID: "studio", Access: fullAccess}, fullAccess},
		{peerState{EnvironmentID: "studio", Access: fullAccess, Removing: true}, ""},
	} {
		d.peers.state = c.state
		var out struct{ Access, Error string }
		if json.Unmarshal(d.peerCommand([]byte(`{"operation":"peer","peer":{"action":"status"}}`)), &out) != nil || out.Error != "" || out.Access != c.want {
			t.Error(c.state, out)
		}
	}
}

func TestPeerMCPEndpoint(t *testing.T) {
	f, api := newFakePeer(t)
	for _, origin := range []string{"https://127.0.0.1:1", "http://localhost:1", "http://127.0.0.1", "http://127.0.0.1:1/x", "http://127.0.0.1:1@elsewhere:2", "http://192.0.2.1:1"} {
		other := &replyAPI{api.client, origin, "owner"}
		if _, _, err := other.approveBridge(context.Background(), fullAccess); err != refused {
			t.Error("approved at", origin)
		}
		if _, err := other.bridge(context.Background(), peerGood); err != refused {
			t.Error("opened", origin)
		}
	}
	for _, grant := range []string{"", "short", "synthetic-grant\r\nX-Other: 1"} {
		if _, err := api.bridge(context.Background(), grant); err != refused {
			t.Error("bad grant")
		}
	}
	if len(f.paths) != 0 {
		t.Error("contacted a server")
	}
	for code, want := range map[int]error{302: refused, 307: refused, 401: refused, 500: refused} {
		f.code = code // the environment read maps every bad status to refused
		if _, err := api.bridge(context.Background(), peerGood); err != want {
			t.Error(code, err)
		}
		if _, _, err := api.approveBridge(context.Background(), fullAccess); code < 500 && err != refused || code >= 500 && err != disconnected {
			t.Error(code, err)
		}
	}
	if slices.Contains(f.paths, "/elsewhere") {
		t.Error("followed a redirect")
	}
	f.code = 0
	f.change = func(path string, m map[string]any) {
		if path == "/.well-known/t3/environment" {
			m["serverVersion"] = "0.1.19"
		}
	}
	if _, err := api.bridge(context.Background(), peerGood); err != refused {
		t.Error("unknown version")
	}
}

func openFakePeer(t *testing.T) (*fakePeer, *peerMCP) {
	t.Helper()
	f, api := newFakePeer(t)
	p, err := api.bridge(context.Background(), peerGood)
	if err != nil {
		t.Fatal(err)
	}
	return f, p
}

func TestPeerMCPCalls(t *testing.T) {
	ctx := context.Background()
	for _, sse := range []bool{false, true} {
		f, p := openFakePeer(t)
		f.sse = sse
		const run = "run:thread:mcp%3Alaunch%3Aab:ordinal:1"
		check := func(tool string, want map[string]any) {
			t.Helper()
			last := f.tools[len(f.tools)-1]
			want["environmentId"] = "studio"
			a, _ := json.Marshal(want)
			b, _ := json.Marshal(last["arguments"])
			if last["name"] != tool || string(a) != string(b) {
				t.Errorf("%v %s, want %s", last["name"], b, a)
			}
		}
		f.tool = map[string]any{"projects": []any{map[string]any{"id": "p1", "title": "Studio", "workspaceRoot": "/x"}, map[string]any{"id": "p0", "title": "Old", "archivedAt": "2026-01-01T00:00:00Z"}}, "nextCursor": nil}
		if got, err := p.projects(ctx, "studio"); err != nil || !slices.Equal(got, []peerProject{{"p1", "Studio"}}) {
			t.Fatal(got, err)
		}
		check("t3_project_list", map[string]any{"cursor": 0, "limit": 100})
		f.tool = map[string]any{"projects": []any{}, "nextCursor": 0}
		if _, err := p.projects(ctx, "studio"); err != disconnected {
			t.Error("cursor loop")
		}

		f.list = map[string]any{"projects": []any{map[string]any{"id": "p1", "defaultModelSelection": map[string]string{"instanceId": "own"}}, map[string]any{"id": "p2", "defaultModelSelection": nil}}, "nextCursor": nil}
		f.tool = map[string]any{"threadId": "mcp:launch:ab", "projectId": "p1", "runId": run}
		if got, err := p.launch(ctx, "studio", "p1", "Hello\n there", peerKey, fullAccess, nil); err != nil || got != (peerRun{"mcp:launch:ab", run, "mcp:launch:ab"}) {
			t.Fatal(got, err)
		}
		check("t3_thread_launch", map[string]any{"projectId": "p1", "title": "Hello there", "message": "Hello\n there", "runtimeMode": "full-access", "clientRequestId": peerKey})
		if _, err := p.launch(ctx, "studio", "p2", "Hello", peerKey, peerAccess, nil); err != disconnected {
			t.Error("another project's thread")
		}
		check("t3_thread_launch", map[string]any{"projectId": "p2", "title": "Hello", "message": "Hello", "runtimeMode": "approval-required", "clientRequestId": peerKey, "modelSelection": map[string]string{"instanceId": "codex", "model": "gpt-6.3-astra"}})
		if _, err := p.launch(ctx, "studio", "p3", "Hello", peerKey, fullAccess, nil); err != refused {
			t.Error("unlisted project")
		}

		f.tool = map[string]any{"threadId": "mcp:launch:ab", "messageId": "message:1", "runId": run}
		if got, err := p.send(ctx, "studio", "mcp:launch:ab", "More", peerKey); err != nil || got != (peerRun{"mcp:launch:ab", run, "message:1"}) {
			t.Fatal(got, err)
		}
		check("t3_thread_send", map[string]any{"threadId": "mcp:launch:ab", "message": "More", "mode": "queue", "clientRequestId": peerKey})
		if _, err := p.send(ctx, "studio", "other", "More", peerKey); err != disconnected {
			t.Error("another thread")
		}

		for status, want := range map[string]error{"interrupt_requested": nil, "completed": runEnded, "interrupted": runEnded, "new_state": disconnected} {
			f.tool = map[string]any{"threadId": "th", "runId": run, "status": status}
			if err := p.interrupt(ctx, "studio", "th", run, peerKey); err != want {
				t.Error(status, err)
			}
		}
		check("t3_thread_interrupt", map[string]any{"threadId": "th", "runId": run, "clientRequestId": peerKey})
		f.tool = map[string]any{"threadId": "th", "runId": nil, "status": "no_active_run"}
		if err := p.interrupt(ctx, "studio", "th", run, peerKey); err != runEnded {
			t.Error(err)
		}
		f.tool = map[string]any{"threadId": "th", "runId": "run:2", "status": "interrupt_requested"}
		if err := p.interrupt(ctx, "studio", "th", run, peerKey); err != disconnected {
			t.Error("another run")
		}

		f.tool = map[string]any{"sequence": 4}
		if err := p.cancelQueued(ctx, "studio", "th", run); err != nil {
			t.Error(err)
		}
		check("t3_queue", map[string]any{"action": "cancel", "threadId": "th", "queuedRunId": run})
	}
}

func TestPeerMCPRefusesBadInput(t *testing.T) {
	f, p := openFakePeer(t)
	ctx := context.Background()
	launch := func(env, project, text, id string) error {
		_, err := p.launch(ctx, env, project, text, id, fullAccess, nil)
		return err
	}
	send := func(env, thread, text, id string) error {
		_, err := p.send(ctx, env, thread, text, id)
		return err
	}
	for i, err := range []error{
		launch("phone", "p", "x", peerKey), launch("local", "p", "x", peerKey), launch("", "p", "x", peerKey),
		launch("studio", "", "x", peerKey), launch("studio", "p", " \n", peerKey), launch("studio", "p", "\x01", peerKey), launch("studio", "p", "x", "id"),
		launch("studio", "p", strings.Repeat("x", 32<<10+1), peerKey),
		send("phone", "th", "x", peerKey), send("studio", "", "x", peerKey), send("studio", "th", "", peerKey), send("studio", "th", "x", ""),
		p.interrupt(ctx, "phone", "th", "run", peerKey), p.interrupt(ctx, "studio", "th", "", peerKey), p.interrupt(ctx, "studio", "", "run", peerKey), p.interrupt(ctx, "studio", "th", "run", ""),
		p.cancelQueued(ctx, "studio", "th", ""), p.cancelQueued(ctx, "studio", "", "run"),
	} {
		if err != refused {
			t.Error(i, err)
		}
	}
	if len(f.tools) != 0 {
		t.Error("sent invalid input")
	}
}

func TestPeerMCPErrors(t *testing.T) {
	f, p := openFakePeer(t)
	ctx := context.Background()
	send := func() error { _, err := p.send(ctx, "studio", "th", "x", peerKey); return err }
	for code, want := range map[string]error{"capability_denied": refused, "run_not_found": refused, "runtime_mode_escalation_denied": refused, "orchestration_error": disconnected, "unknown": disconnected} {
		for _, failed := range []bool{true, false} {
			f.failed, f.tool = failed, map[string]any{"_tag": "OrchestratorMcpFailure", "code": code, "message": "private detail"}
			if err := send(); err != want {
				t.Error(code, err)
			}
		}
	}
	f.failed, f.tool = false, "not an object"
	if err := send(); err != disconnected {
		t.Error(err)
	}
	for code, want := range map[int]error{-32602: refused, -32603: disconnected} {
		f.change = func(_ string, m map[string]any) {
			delete(m, "result")
			m["error"] = map[string]any{"code": code, "message": "private detail"}
		}
		if err := send(); err != want {
			t.Error(code, err)
		}
	}
	f.change = func(_ string, m map[string]any) { m["id"] = 9999 }
	if err := send(); err != disconnected {
		t.Error("another request's answer")
	}
	for code, want := range map[int]error{307: refused, 401: refused, 403: refused, 404: disconnected, 408: disconnected, 500: disconnected} {
		f.code = code
		if err := send(); err != want {
			t.Error(code, err)
		}
	}
	if slices.Contains(f.paths, "/elsewhere") {
		t.Error("followed a redirect")
	}
	f.Close()
	if err := send(); err != disconnected {
		t.Error(err)
	}
}

// Two disposable genuine T3 0.1.18 servers in a loopback-only namespace with TMPDIR on tmpfs.
// No provider configuration or login is imported from the host.
func TestPeerMCPRealServer(t *testing.T) {
	provider := os.Getenv("JESUSD_PEER_FIXTURE")
	if provider == "" {
		t.Skip("needs JESUSD_PEER_FIXTURE")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 || ifs[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("loopback-only namespace required")
	}
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Second)
	defer cancel()
	start := func() *daemon {
		d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
		must(d.prepare(scratch(t)))
		cfg, _ := json.Marshal(map[string]any{"enableProviderUpdateChecks": false, "providers": map[string]any{"codex": map[string]string{"binaryPath": provider}}})
		must(publish(filepath.Join(d.base, "userdata/settings.json"), cfg))
		must(d.start())
		t.Cleanup(d.stop)
		must(d.ready(ctx))
		return d
	}
	phone, studio := start(), start()
	cmd := exec.CommandContext(ctx, studio.t3, "auth", "pairing", "create", "--base-dir", studio.base, "--ttl", "5m", "--json")
	cmd.Env, cmd.Dir = studio.env(), studio.work
	out, err := cmd.Output()
	must(err)
	var pair struct{ Credential, Token string }
	must(json.Unmarshal(out, &pair))
	if pair.Credential == "" {
		pair.Credential = pair.Token
	}
	owner, releaseOwner, err := phone.replyAPI(ctx, "orchestration:read", "orchestration:operate", "access:read", "access:write")
	must(err)
	defer releaseOwner()
	must(owner.call(ctx, "peerLinks.link", map[string]any{"url": fmt.Sprintf("http://127.0.0.1:%d", studio.port), "pairingCode": pair.Credential, "access": "approval-required"}, nil))
	remote, releaseRemote, err := studio.replyAPI(ctx, "orchestration:read")
	must(err)
	defer releaseRemote()
	var env struct{ EnvironmentID string }
	must(remote.get(ctx, "/.well-known/t3/environment", &env))

	plain, releasePlain, err := phone.replyAPI(ctx, "orchestration:read", "orchestration:operate")
	must(err)
	if _, _, err := plain.approveBridge(ctx, peerAccess); err != refused {
		t.Fatal("approved without access:write", err)
	}
	if _, err := plain.bridge(ctx, plain.token); err != refused {
		t.Fatal("session token opened MCP", err)
	}
	approver, releaseApprover, err := phone.replyAPI(ctx, "orchestration:read", "orchestration:operate", "access:write")
	must(err)
	// The receiver has no more, so the grant hasn't either.
	grant, access, err := approver.approveBridge(ctx, fullAccess)
	must(err)
	if access != peerAccess {
		t.Fatal("grant above its approver", access)
	}
	releaseApprover()
	p, err := plain.bridge(ctx, grant)
	must(err)
	defer p.close()
	releasePlain() // the grant works on its own from here
	t.Log("conversation header:", p.conversation != "")

	projects, err := p.projects(ctx, env.EnvironmentID)
	must(err)
	if len(projects) != 1 || projects[0].Title == "" {
		t.Fatal("projects", len(projects))
	}
	first, err := p.launch(ctx, env.EnvironmentID, projects[0].ID, "SlowStudio906", peerKey, peerAccess, nil)
	must(err)
	again, err := p.launch(ctx, env.EnvironmentID, projects[0].ID, "SlowStudio906", peerKey, peerAccess, nil)
	must(err)
	if again != first {
		t.Fatal("launch retry differs", first, again)
	}
	type record struct {
		Messages []struct{ ID, Role, Text string }
		Runs     []struct{ ID, Status string }
	}
	read := func() (r record) {
		t.Helper()
		var raw json.RawMessage
		must(remote.get(ctx, "/api/orchestration/threads/"+url.PathEscape(first.ThreadID), &raw))
		if json.Unmarshal(raw, &r) != nil || len(r.Runs) == 0 {
			var nested struct{ Thread, Projection record }
			json.Unmarshal(raw, &nested)
			if r = nested.Projection; len(r.Runs) == 0 {
				r = nested.Thread
			}
		}
		if len(r.Runs) == 0 {
			t.Fatalf("unknown snapshot: %s", bytes.TrimSpace(raw[:min(len(raw), 1500)]))
		}
		return r
	}
	for _, m := range read().Messages {
		t.Logf("message %s %s, thread %s", m.Role, m.ID, first.ThreadID)
	}
	if m := read().Messages; len(m) == 0 || m[0].ID != first.MessageID {
		t.Error("launch message id differs from thread id")
	}
	second, err := p.send(ctx, env.EnvironmentID, first.ThreadID, "go on", "a1ba936b-a99a-44de-97fa-a1ca13f19059")
	must(err)
	again, err = p.send(ctx, env.EnvironmentID, first.ThreadID, "go on", "a1ba936b-a99a-44de-97fa-a1ca13f19059")
	must(err)
	if again != second || second.RunID == first.RunID {
		t.Fatal("send retry differs")
	}
	must(p.cancelQueued(ctx, env.EnvironmentID, first.ThreadID, second.RunID))
	t.Log("second cancel:", p.cancelQueued(ctx, env.EnvironmentID, first.ThreadID, second.RunID))
	if err := p.interrupt(ctx, env.EnvironmentID, first.ThreadID, first.RunID+"9", "0c7b0b2e-6f43-4a52-8f7e-1f8b8f2b9c11"); err != refused {
		t.Error("unknown run", err)
	}
	must(p.interrupt(ctx, env.EnvironmentID, first.ThreadID, first.RunID, "0c7b0b2e-6f43-4a52-8f7e-1f8b8f2b9c12"))
	for {
		states := map[string]string{}
		for _, r := range read().Runs {
			states[r.ID] = r.Status
		}
		if states[first.RunID] == "interrupted" {
			t.Log("queued run after cancel:", states[second.RunID])
			if s := states[second.RunID]; s == "running" || s == "completed" || s == "queued" {
				t.Error("cancelled run still ran")
			}
			break
		}
		if ctx.Err() != nil {
			t.Fatal("run not interrupted", states[first.RunID])
		}
		time.Sleep(200 * time.Millisecond)
	}
	if err := p.interrupt(ctx, env.EnvironmentID, first.ThreadID, first.RunID, "0c7b0b2e-6f43-4a52-8f7e-1f8b8f2b9c13"); err != runEnded {
		t.Error("ended run", err)
	}
	// Revoking the grant ends the bridge.
	list, err := phone.auth(ctx, "list", "--json")
	must(err)
	var sessions []struct {
		SessionID string
		Client    struct{ Label string }
	}
	if json.Unmarshal(list, &sessions) != nil {
		var wrapped struct{ Sessions json.RawMessage }
		must(json.Unmarshal(list, &wrapped))
		must(json.Unmarshal(wrapped.Sessions, &sessions))
	}
	for _, s := range sessions {
		if s.Client.Label == peerClient {
			_, err := phone.auth(ctx, "revoke", s.SessionID)
			must(err)
		}
	}
	if _, err := p.projects(ctx, env.EnvironmentID); err != refused {
		t.Error("revoked grant still works", err)
	}
}
