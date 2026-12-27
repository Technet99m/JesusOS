package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os/exec"
	"sort"
	"strings"
	"syscall"
	"time"
)

const (
	projectTitle = "This phone"
	defaultTitle = "New thread"
	maxThreads   = 200
	maxMessages  = 200
	maxText      = 512 << 10 // bytes of message text in one response
	maxMessage   = 64 << 10  // bytes of one message, before a closing "…"
	maxCLI       = 1 << 20
	maxHTTP      = 64 << 20 // T3 caps a transcript at 50 MiB

	// The product image carries its own glibc beside T3.
	productLib = "/product/bin/jos"
	productT3  = productLib + "/t3"
)

// T3 0.1.18's own default for its built-in Codex provider. It is only recorded on the
// thread: creating a thread without a message starts nothing.
var defaultModel = json.RawMessage(`{"instanceId":"codex","model":"gpt-6.3-astra"}`)

type api struct {
	cfg   config
	http  *http.Client
	token string
}

type shell struct {
	Projects []project     `json:"projects"`
	Threads  []shellThread `json:"threads"`
}

type project struct {
	ID         string          `json:"id"`
	Title      string          `json:"title"`
	Root       string          `json:"workspaceRoot"`
	Model      json.RawMessage `json:"defaultModelSelection"`
	ArchivedAt *string         `json:"archivedAt"`
}

type shellThread struct {
	ID        string  `json:"id"`
	ProjectID string  `json:"projectId"`
	Title     string  `json:"title"`
	UpdatedAt string  `json:"updatedAt"`
	DeletedAt *string `json:"deletedAt"`
	Lineage   struct {
		Relationship *string `json:"relationshipToParent"`
	} `json:"lineage"`
}

func run(ctx context.Context, cfg config, req request) (res *response, err error) {
	a := &api{cfg: cfg, http: client(cfg)}
	if err := a.checkServer(ctx); err != nil {
		return nil, err
	}
	session, err := a.login(ctx)
	if err != nil {
		return nil, err
	}
	defer a.logout(session)

	proj, sh, err := a.ensureProject(ctx)
	if err != nil {
		return nil, err
	}
	selected := req.ThreadID
	if req.Operation == "new" {
		if selected, err = a.create(ctx, proj, req.Title); err != nil {
			return nil, err
		}
		// Read it back, so success means that the server has stored it.
		if sh, err = a.shell(ctx); err != nil {
			return nil, err
		}
	}
	res = &response{Project: cleanTitle(proj.Title), Threads: []thread{}}
	threads := projectThreads(sh, proj.ID)
	found := false
	for _, t := range threads {
		found = found || t.ID == selected
	}
	if len(threads) > maxThreads {
		threads = threads[:maxThreads]
	}
	res.Threads = append(res.Threads, threads...)
	if req.Operation == "list" {
		return res, nil
	}
	if !found {
		if req.Operation == "new" {
			return nil, errThread
		}
		return nil, errNotFound
	}
	messages, err := a.messages(ctx, selected)
	if err != nil {
		return nil, err
	}
	res.Selected, res.Messages = selected, &messages
	return res, nil
}

// projectThreads returns the project's own threads, most recently updated first.
func projectThreads(sh *shell, projectID string) []thread {
	var own []shellThread
	for _, t := range sh.Threads {
		sub := t.Lineage.Relationship != nil && *t.Lineage.Relationship == "subagent"
		if t.ProjectID == projectID && t.DeletedAt == nil && !sub && threadID.MatchString(t.ID) {
			own = append(own, t)
		}
	}
	// T3 writes every time as UTC with milliseconds, so text order is time order.
	sort.SliceStable(own, func(i, j int) bool { return own[i].UpdatedAt > own[j].UpdatedAt })
	var out []thread
	for _, t := range own {
		out = append(out, thread{t.ID, cleanTitle(t.Title)})
	}
	return out
}

func client(cfg config) *http.Client {
	return &http.Client{
		// No proxy, no redirects, and only connections that dial has verified.
		Transport: &http.Transport{DisableKeepAlives: true, DisableCompression: true,
			DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) { return dial(ctx, cfg) }},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
}

func (a *api) request(ctx context.Context, method, path string, body any) (*http.Request, error) {
	var in io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		in = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, fmt.Sprintf("http://%s:%d%s", host, a.cfg.port, path), in)
	if err != nil {
		return nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("User-Agent", "jesusos-t3bridge")
	req.Header.Set("X-T3-Orchestration-Protocol", "2")
	if a.token != "" {
		req.Header.Set("Authorization", "Bearer "+a.token)
	}
	return req, nil
}

func (a *api) get(ctx context.Context, path string, into any) (int, error) {
	return a.do(ctx, http.MethodGet, path, nil, into)
}

func (a *api) do(ctx context.Context, method, path string, body, into any) (int, error) {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	req, err := a.request(ctx, method, path, body)
	if err != nil {
		return 0, errInternal
	}
	resp, err := a.http.Do(req)
	if err != nil {
		return 0, wireError(err)
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusOK:
	case http.StatusUnauthorized, http.StatusForbidden:
		return resp.StatusCode, errAuth
	default:
		return resp.StatusCode, errUnavailable
	}
	if json.NewDecoder(io.LimitReader(resp.Body, maxHTTP)).Decode(into) != nil {
		return resp.StatusCode, errUnavailable
	}
	return resp.StatusCode, nil
}

// wireError keeps the reason that dial gave and drops everything else.
func wireError(err error) error {
	var c code
	if errors.As(err, &c) {
		return c
	}
	return errUnavailable
}

// checkServer refuses any other T3 version, because the API differs between versions.
func (a *api) checkServer(ctx context.Context) error {
	var d struct {
		Version string `json:"serverVersion"`
	}
	if _, err := a.get(ctx, "/.well-known/t3/environment", &d); err != nil {
		return err
	}
	if d.Version != wantVersion {
		return errUntrusted
	}
	return nil
}

// childEnv leaves out everything else, including the readiness secret.
func (c config) childEnv() []string {
	env := []string{"HOME=" + c.home, "TMPDIR=" + c.tmp, "PATH=/usr/bin:/bin",
		"T3CODE_TELEMETRY_ENABLED=false", "DO_NOT_TRACK=1"}
	if c.bin == productT3 {
		env = append(env, "LD_LIBRARY_PATH="+productLib)
	}
	return env
}

// t3 runs one CLI command. Its stdout stays in memory and its stderr is discarded.
func (a *api) t3(ctx context.Context, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, a.cfg.bin, args...)
	cmd.Env = a.cfg.childEnv()
	cmd.Dir = a.cfg.work
	cmd.WaitDelay = 2 * time.Second
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	out := &capped{}
	cmd.Stdout = out
	err := cmd.Run()
	return out.b.Bytes(), err
}

type capped struct{ b bytes.Buffer }

func (c *capped) Write(p []byte) (int, error) {
	c.b.Write(p[:min(len(p), maxCLI-c.b.Len())])
	return len(p), nil
}

// login asks the official CLI for a short session that can only read and change
// projects and threads. The CLI writes it to the server's own private data directory.
func (a *api) login(ctx context.Context) (string, error) {
	out, err := a.t3(ctx, "auth", "session", "issue", "--base-dir", a.cfg.base, "--ttl", "5m",
		"--label", "JesusOS assistant", "--json",
		"--scope", "orchestration:read", "--scope", "orchestration:operate")
	var s struct {
		ID    string `json:"sessionId"`
		Token string `json:"token"`
	}
	if err != nil || json.Unmarshal(out, &s) != nil || s.ID == "" || s.Token == "" ||
		strings.HasPrefix(s.ID, "-") {
		return "", errAuth
	}
	a.token = s.Token
	return s.ID, nil
}

// logout is best effort, and runs even after a cancelled request. The session expires
// by itself soon after.
func (a *api) logout(session string) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	a.t3(ctx, "auth", "session", "revoke", "--base-dir", a.cfg.base, session)
	a.token = ""
}

func (a *api) shell(ctx context.Context) (*shell, error) {
	var sh shell
	if _, err := a.get(ctx, "/api/orchestration/shell", &sh); err != nil {
		return nil, err
	}
	return &sh, nil
}

func (a *api) ensureProject(ctx context.Context) (project, *shell, error) {
	for attempt := 0; ; attempt++ {
		sh, err := a.shell(ctx)
		if err != nil {
			return project{}, nil, err
		}
		for _, p := range sh.Projects {
			if p.Root == a.cfg.work && p.ID != "" {
				if p.ArchivedAt != nil {
					return project{}, nil, errProject // the user put it away; don't undo that
				}
				return p, sh, nil
			}
		}
		if attempt > 0 {
			return project{}, nil, errProject
		}
		// Another bridge may add it first, so only the second look decides.
		// `t3 project add` is not used: it would trust whatever answers on the port.
		var done json.RawMessage
		if _, err := a.do(ctx, http.MethodPost, "/api/projects/mutate", map[string]any{
			"type": "project.create", "commandId": uuid(), "projectId": uuid(),
			"title": projectTitle, "workspaceRoot": a.cfg.work}, &done); err == errAuth {
			return project{}, nil, err
		}
	}
}

// create stores an empty thread. Without an initial message T3 starts no run, so no
// provider or model is involved.
func (a *api) create(ctx context.Context, p project, title string) (string, error) {
	model := p.Model
	if len(model) == 0 || string(model) == "null" {
		model = defaultModel
	}
	id := uuid()
	cmd := map[string]any{
		"type": "thread.create", "commandId": uuid(), "threadId": id, "projectId": p.ID,
		"title": defaultTitle, "modelSelection": model,
		// The phone's owner approves commands and edits unless they choose otherwise in T3.
		"runtimeMode": "approval-required", "interactionMode": "default",
		"branch": nil, "worktreePath": nil, "createdBy": "user", "creationSource": "mobile",
	}
	if title != "" {
		cmd["title"], cmd["titleRenamed"] = title, true
	}
	return id, a.call(ctx, "orchestration.dispatchCommand", cmd)
}

func (a *api) messages(ctx context.Context, id string) ([]message, error) {
	var t struct {
		Items []struct {
			Item struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"item"`
		} `json:"items"`
	}
	status, err := a.get(ctx, "/api/orchestration/threads/"+url.PathEscape(id)+"/transcript", &t)
	if status == http.StatusNotFound {
		return nil, errNotFound
	}
	if status != 0 && err == errUnavailable {
		return nil, errThread
	}
	if err != nil {
		return nil, err
	}
	all := []message{}
	for _, i := range t.Items {
		switch {
		case i.Item.Text == "":
		case i.Item.Type == "user_message":
			all = append(all, message{"user", i.Item.Text})
		case i.Item.Type == "assistant_message":
			all = append(all, message{"assistant", i.Item.Text})
		}
	}
	return newest(all), nil
}

// newest keeps messages from the end of the thread within the response limits.
func newest(all []message) []message {
	for i, m := range all {
		if len(m.Text) > maxMessage {
			all[i].Text = strings.ToValidUTF8(m.Text[:maxMessage], "") + "…"
		}
	}
	size, from := 0, len(all)
	for from > 0 && len(all)-from < maxMessages && size+len(all[from-1].Text) <= maxText {
		from--
		size += len(all[from].Text)
	}
	return all[from:]
}

func uuid() string {
	var b [16]byte
	rand.Read(b[:])
	b[6], b[8] = b[6]&0x0f|0x40, b[8]&0x3f|0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:])
}
