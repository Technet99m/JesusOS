package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"sync/atomic"
	"time"
	"unicode"
)

// The phone reaches a linked machine only through its own T3, as an MCP client
// with a grant of its own. The grant itself covers every linked machine
// and thread, so callers must still check which ones a card may use.
const (
	// A chat started from the phone works without T3's approvals. Only the mode of a new thread is
	// chosen here. T3's default and the mode of every existing thread stay as the user set them.
	fullAccess = "full-access"
	// What links had before, and the most an old link, a limited code or a managed machine gives.
	peerAccess   = "approval-required"
	peerClient   = "JesusOS replies"
	peerCallback = "http://127.0.0.1:39999/callback" // nothing listens: the code is read, never delivered
	peerProtocol = "2025-06-18"
	peerLimit    = 4 << 20
)

// T3 refuses the mode of a new thread before it starts anything.
var modeRefused = errors.New("the link allows no such mode")

// The requested run had already ended, so nothing was stopped.
var runEnded = errors.New("the run had already ended")

var (
	peerToken     = regexp.MustCompile(`^[A-Za-z0-9._~+/=-]{16,1000}$`)
	peerSession   = regexp.MustCompile(`^[!-~]{1,256}$`)
	peerRequestID = regexp.MustCompile(`^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$`)
)

type peerProject struct{ ID, Title string }
type peerRun struct{ ThreadID, RunID, MessageID string }

type peerMCP struct {
	client                      *http.Client
	endpoint, local             string
	authorization, conversation string
	next                        atomic.Int64
}

// local returns a client that follows no redirect, and refuses any origin but T3 on loopback.
func (a *replyAPI) local() (*http.Client, error) {
	u, err := url.Parse(a.origin)
	if err != nil || u.Port() == "" || a.origin != "http://127.0.0.1:"+u.Port() || a.client == nil || a.client.Transport == nil {
		return nil, refused
	}
	return &http.Client{Transport: a.client.Transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}, nil
}

// peerStatus separates a definite refusal from an answer that leaves the outcome unknown.
func peerStatus(status int) error {
	switch {
	case status >= 200 && status < 300:
		return nil
	case status >= 300 && status < 500 && status != http.StatusNotFound && status != http.StatusRequestTimeout:
		return refused
	}
	return disconnected
}

// peerScopes are the scopes T3 gives an agent session with this access.
func peerScopes(access string) []string {
	scopes := []string{"orchestration:operate", "orchestration:read"}
	if access == fullAccess {
		scopes = append(scopes, "settings:write", "source-control:write")
	}
	return scopes
}

// approveBridge asks T3 for the grant, and for no more than the link itself has. Call it only when
// the user pressed Approve. If this T3 can't give that much, it takes what links had before. It
// returns the access it got. The receiver needs access:write besides the granted scopes. Only it is
// sent to the two consent endpoints, and the caller must release it afterwards.
func (a *replyAPI) approveBridge(ctx context.Context, access string) (string, string, error) {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	client, err := a.local()
	if err != nil {
		return "", "", err
	}
	post := func(path, kind string, body []byte, owner bool, result any) error {
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.origin+path, bytes.NewReader(body))
		if err != nil {
			return refused
		}
		req.Header.Set("Content-Type", kind)
		if owner {
			req.Header.Set("Authorization", "Bearer "+a.token)
		}
		resp, err := client.Do(req)
		if err != nil {
			return disconnected
		}
		defer resp.Body.Close()
		if err := peerStatus(resp.StatusCode); err != nil {
			return err
		}
		if json.NewDecoder(io.LimitReader(resp.Body, 64<<10)).Decode(result) != nil {
			return disconnected
		}
		return nil
	}
	postJSON := func(path string, body any, owner bool, result any) error {
		data, err := json.Marshal(body)
		if err != nil {
			return refused
		}
		return post(path, "application/json", data, owner, result)
	}

	var registered struct {
		ClientID string `json:"client_id"`
	}
	if err := postJSON("/oauth/mcp/register", map[string]any{"client_name": peerClient, "redirect_uris": []string{peerCallback}, "token_endpoint_auth_method": "none"}, false, &registered); err != nil {
		return "", "", err
	}
	if registered.ClientID == "" {
		return "", "", refused
	}
	verifier, state, resource := secret(), secret(), a.origin+"/mcp"
	challenge := sha256.Sum256([]byte(verifier))
	authorization := map[string]string{"response_type": "code", "client_id": registered.ClientID, "redirect_uri": peerCallback,
		"code_challenge": base64.RawURLEncoding.EncodeToString(challenge[:]), "code_challenge_method": "S256", "state": state, "resource": resource}

	var consent struct {
		ClientName, RedirectHost, EnvironmentHost, CSRFToken string
		OneClickAccess                                       []string
	}
	if err := postJSON("/oauth/mcp/approval", authorization, true, &consent); err != nil {
		return "", "", err
	}
	if consent.ClientName != peerClient || "http://"+consent.RedirectHost+"/callback" != peerCallback || "http://"+consent.EnvironmentHost != a.origin ||
		consent.CSRFToken == "" {
		return "", "", refused
	}
	if !slices.Contains(consent.OneClickAccess, access) {
		access = peerAccess
	}
	if !slices.Contains(consent.OneClickAccess, access) {
		return "", "", refused
	}
	var decided struct{ RedirectTo string }
	if err := postJSON("/oauth/mcp/decision", map[string]any{"authorization": authorization,
		"decision": map[string]string{"_tag": "browser-session", "access": access, "csrfToken": consent.CSRFToken}}, true, &decided); err != nil {
		return "", "", err
	}
	code, ok := peerCode(decided.RedirectTo, state, a.origin)
	if !ok {
		return "", "", refused
	}
	var issued struct {
		AccessToken string `json:"access_token"`
		TokenType   string `json:"token_type"`
		Scope       string
	}
	form := url.Values{"grant_type": {"authorization_code"}, "code": {code}, "redirect_uri": {peerCallback}, "client_id": {registered.ClientID}, "code_verifier": {verifier}, "resource": {resource}}
	if err := post("/oauth/mcp/token", "application/x-www-form-urlencoded", []byte(form.Encode()), false, &issued); err != nil {
		return "", "", err
	}
	scopes := strings.Fields(issued.Scope)
	slices.Sort(scopes)
	if !strings.EqualFold(issued.TokenType, "Bearer") || !peerToken.MatchString(issued.AccessToken) || !slices.Equal(scopes, peerScopes(access)) {
		return "", "", refused
	}
	return issued.AccessToken, access, nil
}

// peerCode reads the code from exactly our callback, for exactly this attempt.
func peerCode(redirect, state, issuer string) (string, bool) {
	base, query, found := strings.Cut(redirect, "?")
	q, err := url.ParseQuery(query)
	if !found || err != nil || base != peerCallback || q.Has("error") ||
		len(q["state"]) != 1 || len(q["code"]) != 1 || len(q["iss"]) != 1 ||
		subtle.ConstantTimeCompare([]byte(q.Get("state")), []byte(state)) != 1 || q.Get("iss") != issuer || q.Get("code") == "" {
		return "", false
	}
	return q.Get("code"), true
}

// bridge opens the phone's own MCP endpoint. The grant goes nowhere else, and
// the receiver's token never goes to /mcp. The result outlives the receiver.
func (a *replyAPI) bridge(ctx context.Context, grant string) (*peerMCP, error) {
	client, err := a.local()
	if err != nil {
		return nil, err
	}
	if !peerToken.MatchString(grant) {
		return nil, refused
	}
	var env struct{ EnvironmentID, ServerVersion string }
	if err := (&replyAPI{client, a.origin, a.token}).get(ctx, "/.well-known/t3/environment", &env); err != nil {
		if err == refused {
			return nil, refused
		}
		return nil, disconnected
	}
	if env.ServerVersion != "0.1.18" || !routeID.MatchString(env.EnvironmentID) {
		return nil, refused
	}
	p := &peerMCP{client: client, endpoint: a.origin + "/mcp", local: env.EnvironmentID, authorization: "Bearer " + grant}
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	var hello struct{ ProtocolVersion string }
	header, err := p.post(ctx, "initialize", map[string]any{"protocolVersion": peerProtocol, "capabilities": map[string]any{}, "clientInfo": map[string]string{"name": peerClient, "version": "1"}}, &hello)
	if err != nil {
		return nil, err
	}
	p.conversation = header.Get("Mcp-Session-Id")
	if hello.ProtocolVersion != peerProtocol || p.conversation != "" && !peerSession.MatchString(p.conversation) {
		return nil, refused
	}
	if _, err := p.post(ctx, "notifications/initialized", nil, nil); err != nil {
		return nil, err
	}
	return p, nil
}

// close drops idle connections. The grant stays valid until T3 revokes or expires it.
func (p *peerMCP) close() { p.client.CloseIdleConnections() }

type peerReply struct {
	ID     json.RawMessage
	Result json.RawMessage
	Error  *struct{ Code int }
}

// post sends one JSON-RPC message. A nil result makes it a notification.
func (p *peerMCP) post(ctx context.Context, method string, params, result any) (http.Header, error) {
	message := map[string]any{"jsonrpc": "2.0", "method": method}
	if params != nil {
		message["params"] = params
	}
	id := p.next.Add(1)
	if result != nil {
		message["id"] = id
	}
	data, err := json.Marshal(message)
	if err != nil {
		return nil, refused
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, p.endpoint, bytes.NewReader(data))
	if err != nil {
		return nil, refused
	}
	req.Header.Set("Authorization", p.authorization)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	req.Header.Set("Mcp-Protocol-Version", peerProtocol)
	if p.conversation != "" {
		req.Header.Set("Mcp-Session-Id", p.conversation)
	}
	resp, err := p.client.Do(req)
	if err != nil {
		return nil, disconnected
	}
	defer resp.Body.Close()
	if err := peerStatus(resp.StatusCode); err != nil {
		return nil, err
	}
	if result == nil {
		return resp.Header, nil
	}
	reply, err := readPeer(resp, id)
	if err != nil {
		return nil, err
	}
	if reply.Error != nil {
		// Parse, request, method and parameter errors come before any effect.
		if c := reply.Error.Code; c == -32700 || c <= -32600 && c >= -32602 {
			return nil, refused
		}
		return nil, disconnected
	}
	if len(reply.Result) == 0 || json.Unmarshal(reply.Result, result) != nil {
		return nil, disconnected
	}
	return resp.Header, nil
}

// readPeer returns the reply with this id. An event stream may stay open after it.
func readPeer(resp *http.Response, id int64) (*peerReply, error) {
	body := io.LimitReader(resp.Body, peerLimit)
	match := func(data []byte) *peerReply {
		var r peerReply
		var got int64
		if json.Unmarshal(data, &r) != nil || json.Unmarshal(r.ID, &got) != nil || got != id || (r.Error == nil) == (len(r.Result) == 0) {
			return nil
		}
		return &r
	}
	kind, _, _ := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	switch kind {
	case "application/json":
		data, err := io.ReadAll(body)
		if r := match(data); err == nil && r != nil {
			return r, nil
		}
	case "text/event-stream":
		reader := bufio.NewReader(body)
		var event []byte
		for {
			line, err := reader.ReadBytes('\n')
			if err != nil {
				return nil, disconnected
			}
			line = bytes.TrimRight(line, "\r\n")
			if data, ok := bytes.CutPrefix(line, []byte("data:")); ok {
				event = append(append(event, bytes.TrimPrefix(data, []byte(" "))...), '\n')
			} else if len(line) == 0 {
				if r := match(event); r != nil {
					return r, nil
				}
				event = nil
			}
		}
	}
	return nil, disconnected
}

// call runs one of the tools named in this file on a linked machine, never on the phone itself.
func (p *peerMCP) call(ctx context.Context, env, tool string, args map[string]any, result any) error {
	err := p.invoke(ctx, env, tool, args, result)
	if err == modeRefused {
		return refused
	}
	return err
}

// invoke is call, but tells modeRefused apart.
func (p *peerMCP) invoke(ctx context.Context, env, tool string, args map[string]any, result any) error {
	if !routeID.MatchString(env) || env == p.local || env == "local" {
		return refused
	}
	args["environmentId"] = env
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	var out struct {
		IsError           bool
		StructuredContent json.RawMessage
		Content           []struct{ Type, Text string }
	}
	if _, err := p.post(ctx, "tools/call", map[string]any{"name": tool, "arguments": args}, &out); err != nil {
		return err
	}
	value := out.StructuredContent
	if (len(value) == 0 || string(value) == "null") && len(out.Content) == 1 && out.Content[0].Type == "text" {
		value = json.RawMessage(out.Content[0].Text)
	}
	var failure struct {
		Tag  string `json:"_tag"`
		Code string
	}
	bad := json.Unmarshal(value, &failure) != nil
	if out.IsError || failure.Tag != "" {
		// T3 checks these before acting. orchestration_error may follow a lost
		// answer from the linked machine, so the command may have run there.
		switch failure.Code {
		case "runtime_mode_escalation_denied":
			return modeRefused
		case "capability_denied", "parent_not_active", "provider_unavailable", "model_unavailable",
			"interaction_mode_escalation_denied", "thread_not_found", "run_not_found",
			"thread_not_sendable", "thread_not_interruptible", "invalid_request", "thread_credential_required", "target_required":
			return refused
		}
		return disconnected
	}
	if bad || json.Unmarshal(value, result) != nil {
		return disconnected
	}
	return nil
}

func peerText(text string) bool { return strings.TrimSpace(text) != "" && len(text) <= 32<<10 }

type peerListing struct {
	peerProject
	DefaultModelSelection json.RawMessage
	ArchivedAt, DeletedAt *string
}

func (p *peerMCP) listing(ctx context.Context, env string) ([]peerListing, error) {
	list, cursor := []peerListing{}, int64(0)
	for range 20 {
		var page struct {
			Projects   []peerListing
			NextCursor *int64
		}
		if err := p.call(ctx, env, "t3_project_list", map[string]any{"cursor": cursor, "limit": 100}, &page); err != nil {
			return nil, err
		}
		for _, project := range page.Projects {
			if !routeID.MatchString(project.ID) {
				return nil, disconnected
			}
			list = append(list, project)
		}
		if page.NextCursor == nil {
			return list, nil
		}
		if *page.NextCursor <= cursor {
			return nil, disconnected
		}
		cursor = *page.NextCursor
	}
	return nil, refused
}

func (p *peerMCP) projects(ctx context.Context, env string) ([]peerProject, error) {
	list, err := p.listing(ctx, env)
	if err != nil {
		return nil, err
	}
	out := []peerProject{}
	for _, l := range list {
		if l.ArchivedAt == nil && l.DeletedAt == nil {
			out = append(out, l.peerProject)
		}
	}
	return out, nil
}

func peerTitle(text string) string {
	words := strings.Join(strings.FieldsFunc(text, func(r rune) bool { return unicode.IsSpace(r) || unicode.IsControl(r) }), " ")
	if r := []rune(words); len(r) > 60 {
		return strings.TrimSpace(string(r[:60])) + "…"
	}
	return words
}

// launch uses the validated choice or the project's default, falling back to
// the phone default if the project has none. Reusing id returns the
// same thread and run. After disconnected, only a retry with that id is safe.
// After modeRefused nothing has started, and a lower access may work.
func (p *peerMCP) launch(ctx context.Context, env, project, text, id, access string, selection *cardModel) (peerRun, error) {
	title := peerTitle(text)
	if !routeID.MatchString(project) || !peerText(text) || title == "" || !peerRequestID.MatchString(id) {
		return peerRun{}, refused
	}
	list, err := p.listing(ctx, env)
	if err != nil {
		return peerRun{}, err
	}
	i := slices.IndexFunc(list, func(l peerListing) bool { return l.ID == project })
	if i < 0 {
		return peerRun{}, refused
	}
	args := map[string]any{"projectId": project, "title": title, "message": text, "runtimeMode": access, "clientRequestId": id}
	if selection != nil {
		args["modelSelection"] = *selection
	} else if model := list[i].DefaultModelSelection; len(model) == 0 || string(model) == "null" {
		args["modelSelection"] = map[string]string{"instanceId": "codex", "model": "gpt-6.3-astra"}
	}
	var out struct{ ThreadID, ProjectID, RunID string }
	if err := p.invoke(ctx, env, "t3_thread_launch", args, &out); err != nil {
		return peerRun{}, err
	}
	if out.ProjectID != project || !turnID.MatchString(out.ThreadID) || !turnID.MatchString(out.RunID) {
		return peerRun{}, disconnected
	}
	// T3 returns no message id here. Its first message has the thread's id.
	return peerRun{out.ThreadID, out.RunID, out.ThreadID}, nil
}

// send adds a turn after any current one. The same rules for id apply.
func (p *peerMCP) send(ctx context.Context, env, thread, text, id string) (peerRun, error) {
	if !turnID.MatchString(thread) || !peerText(text) || !peerRequestID.MatchString(id) {
		return peerRun{}, refused
	}
	var out peerRun
	if err := p.call(ctx, env, "t3_thread_send", map[string]any{"threadId": thread, "message": text, "mode": "queue", "clientRequestId": id}, &out); err != nil {
		return peerRun{}, err
	}
	if out.ThreadID != thread || !turnID.MatchString(out.RunID) || !turnID.MatchString(out.MessageID) {
		return peerRun{}, disconnected
	}
	return out, nil
}

// interrupt asks for exactly this run to stop. nil means requested; runEnded means it was already over.
func (p *peerMCP) interrupt(ctx context.Context, env, thread, run, id string) error {
	if !turnID.MatchString(thread) || !turnID.MatchString(run) || !peerRequestID.MatchString(id) {
		return refused
	}
	var out struct{ ThreadID, RunID, Status string }
	if err := p.call(ctx, env, "t3_thread_interrupt", map[string]any{"threadId": thread, "runId": run, "clientRequestId": id}, &out); err != nil {
		return err
	}
	if out.ThreadID != thread {
		return disconnected
	}
	switch out.Status {
	case "interrupt_requested", "completed", "failed", "cancelled", "interrupted", "rolled_back":
		if out.RunID != run {
			return disconnected
		}
		if out.Status == "interrupt_requested" {
			return nil
		}
		return runEnded
	case "no_active_run":
		return runEnded
	}
	return disconnected
}

// cancelQueued removes a run that has not started. Once it has left the queue, T3 answers
// with its general error, which is disconnected here. Then interrupt tells what became of it.
func (p *peerMCP) cancelQueued(ctx context.Context, env, thread, run string) error {
	if !turnID.MatchString(thread) || !turnID.MatchString(run) {
		return refused
	}
	var out struct{ Sequence *int64 }
	if err := p.call(ctx, env, "t3_queue", map[string]any{"action": "cancel", "threadId": thread, "queuedRunId": run}, &out); err != nil {
		return err
	}
	if out.Sequence == nil {
		return disconnected
	}
	return nil
}
