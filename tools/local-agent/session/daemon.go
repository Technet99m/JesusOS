package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"
)

const (
	bootLimit   = 60 * time.Second
	callLimit   = 60 * time.Second
	phoneLimit  = 30 * time.Second
	turnLimit   = 10 * time.Minute
	retryLimit  = 5 * time.Second // For a connection that keeps failing.
	stopGrace   = 5 * time.Second
	readLimit   = 5 * time.Second
	writeLimit  = 10 * time.Second
	maxRequest  = 64 << 10
	maxText     = 16 << 10
	maxReply    = 1 << 20 // Bytes of answer text in one turn.
	maxDelta    = 4 << 10
	maxSessions = 8
)

type event struct {
	Event     string `json:"event"`
	SignedIn  *bool  `json:"signedIn,omitempty"`
	HasThread *bool  `json:"hasThread,omitempty"`
	Text      string `json:"text,omitempty"`
	Code      code   `json:"code,omitempty"`
}

type request struct {
	Op   string  `json:"op"`
	Text *string `json:"text"`
}

// operation is new, resume, send or phone_status. Only one runs at a time.
type operation struct {
	cancel context.CancelFunc
	done   chan struct{}
}

type daemon struct {
	o options

	serverMu sync.Mutex // Guards the life of server.
	server   *codex

	mu     sync.Mutex // Guards active, thread and codex.seen.
	active *operation
	thread string
}

func newDaemon(o options) *daemon { return &daemon{o: o} }

func (d *daemon) serve(ctx context.Context, address string, ready func()) error {
	if _, err := d.o.appUID(); err != nil {
		return err
	}
	if err := d.o.prepare(); err != nil {
		return err
	}
	d.thread = d.o.savedThread()
	l, err := net.Listen("unix", address)
	if err != nil {
		return failed
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	context.AfterFunc(ctx, func() { l.Close() })
	ready()
	slots := make(chan struct{}, maxSessions)
	var sessions sync.WaitGroup
	for {
		conn, err := l.Accept()
		if ctx.Err() != nil {
			if err == nil {
				conn.Close()
			}
			break
		}
		if err != nil {
			time.Sleep(100 * time.Millisecond) // For example, too many open files.
			continue
		}
		if !d.trusted(conn.(*net.UnixConn)) {
			conn.Close()
			continue
		}
		select {
		case slots <- struct{}{}:
			sessions.Go(func() {
				defer func() { <-slots }()
				d.session(ctx, conn)
			})
		default:
			(&client{conn: conn}).send(event{Event: "error", Code: busy})
			conn.Close()
		}
	}
	sessions.Wait()
	d.serverMu.Lock()
	defer d.serverMu.Unlock()
	if d.server != nil {
		d.server.close()
	}
	return nil
}

// trusted reads the pin each time, since reinstalling the app can change its UID.
func (d *daemon) trusted(conn *net.UnixConn) bool {
	uid, err := d.o.appUID()
	if err != nil {
		return false
	}
	raw, err := conn.SyscallConn()
	if err != nil {
		return false
	}
	var peer *syscall.Ucred
	var peerErr error
	err = raw.Control(func(fd uintptr) {
		peer, peerErr = syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
	})
	return err == nil && peerErr == nil && peer != nil && peer.Uid == uid
}

type client struct{ conn net.Conn }

func (c *client) send(e event) error {
	var out bytes.Buffer
	enc := json.NewEncoder(&out)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(e); err != nil {
		return err
	}
	c.conn.SetWriteDeadline(time.Now().Add(writeLimit))
	_, err := c.conn.Write(out.Bytes())
	return err
}

// say streams text in bounded pieces that never split a character.
func (c *client) say(text string) error {
	for len(text) > 0 {
		n := min(maxDelta, len(text))
		for n < len(text) && !utf8.RuneStart(text[n]) {
			n--
		}
		if err := c.send(event{Event: "delta", Text: text[:n]}); err != nil {
			return err
		}
		text = text[n:]
	}
	return nil
}

func parse(line []byte) (request, bool) {
	var r request
	d := json.NewDecoder(bytes.NewReader(line))
	d.DisallowUnknownFields()
	if !utf8.Valid(line) || d.Decode(&r) != nil || d.Decode(new(any)) != io.EOF {
		return r, false
	}
	switch r.Op {
	case "status", "new", "resume", "stop", "phone_status":
		return r, r.Text == nil
	case "send":
		return r, r.Text != nil && strings.TrimSpace(*r.Text) != "" &&
			len(*r.Text) <= maxText && !strings.ContainsRune(*r.Text, 0)
	}
	return r, false
}

func (d *daemon) session(ctx context.Context, conn net.Conn) {
	defer conn.Close()
	c := &client{conn}
	conn.SetReadDeadline(time.Now().Add(readLimit))
	in := bufio.NewReaderSize(conn, maxRequest)
	line, err := in.ReadSlice('\n')
	r, ok := parse(line)
	if err != nil || !ok {
		c.send(event{Event: "error", Code: failed})
		return
	}
	conn.SetReadDeadline(time.Time{})
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	go func() { // The end of the client's input means that it left.
		io.Copy(io.Discard, in)
		cancel()
	}()

	switch r.Op {
	case "status":
		var signedIn, hasThread bool
		if signedIn, hasThread, err = d.status(ctx); err == nil {
			c.send(event{Event: "status", SignedIn: &signedIn, HasThread: &hasThread})
			return
		}
	case "stop":
		d.stop()
	default:
		err = d.operate(ctx, func(ctx context.Context) error { return d.run(ctx, c, r) })
	}
	if err != nil {
		answer := failed
		errors.As(err, &answer)
		c.send(event{Event: "error", Code: answer})
		return
	}
	c.send(event{Event: "done"})
}

func (d *daemon) operate(ctx context.Context, f func(context.Context) error) error {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	op := &operation{cancel, make(chan struct{})}
	d.mu.Lock()
	if d.active != nil {
		d.mu.Unlock()
		return busy
	}
	d.active = op
	d.mu.Unlock()
	defer func() {
		d.mu.Lock()
		d.active = nil
		d.mu.Unlock()
		close(op.done)
	}()
	return f(ctx)
}

// stop returns once the active operation, if any, has ended.
func (d *daemon) stop() {
	d.mu.Lock()
	op := d.active
	d.mu.Unlock()
	if op != nil {
		op.cancel()
		<-op.done
	}
}

// connect returns a running app-server. A changed sign-in needs a new one, but
// never at the cost of an operation: that is marked active before it connects.
func (d *daemon) connect(ctx context.Context, own bool) (*codex, error) {
	d.serverMu.Lock()
	defer d.serverMu.Unlock()
	if d.server != nil && d.server.alive() {
		d.mu.Lock()
		idle := own || d.active == nil
		d.mu.Unlock()
		if !idle || d.server.auth == d.o.authStamp() {
			return d.server, nil
		}
	}
	if d.server != nil {
		d.server.close()
		d.server = nil
	}
	if ctx.Err() != nil {
		return nil, stopped
	}
	server, err := d.o.launch(ctx)
	if err != nil {
		if ctx.Err() != nil {
			return nil, stopped
		}
		return nil, err
	}
	d.server = server
	return server, nil
}

func (d *daemon) status(ctx context.Context) (signedIn, hasThread bool, err error) {
	c, err := d.connect(ctx, false)
	if err != nil {
		return false, false, err
	}
	if signedIn, err = c.signedIn(ctx); err != nil {
		return false, false, err
	}
	_, err = d.saved(ctx, c)
	if err != nil && err != error(noThread) {
		return false, false, err
	}
	return signedIn, err == nil, nil
}

// signedIn reads the local account only. It refreshes and reveals nothing.
func (c *codex) signedIn(ctx context.Context) (bool, error) {
	var r struct{ Account *struct{ Type string } }
	if err := c.call(ctx, callLimit, "account/read", map[string]any{"refreshToken": false}, &r); err != nil {
		return false, err
	}
	return r.Account != nil && (r.Account.Type == "chatgpt" || r.Account.Type == "apiKey"), nil
}

type threadReply struct {
	Thread struct {
		ID, Cwd   string
		Ephemeral bool
	}
}

// saved returns the saved thread if Codex can still read it.
func (d *daemon) saved(ctx context.Context, c *codex) (string, error) {
	d.mu.Lock()
	id, seen := d.thread, c.seen
	d.mu.Unlock()
	if id == "" {
		return "", noThread
	}
	if id == seen {
		return id, nil
	}
	var r threadReply
	err := c.call(ctx, callLimit, "thread/read", map[string]any{"threadId": id}, &r)
	if errors.Is(err, rejected{}) {
		return "", noThread
	}
	if err != nil {
		return "", err
	}
	if r.Thread.ID != id || r.Thread.Cwd != d.o.work {
		return "", noThread
	}
	d.mu.Lock()
	c.seen = id
	d.mu.Unlock()
	return id, nil
}

// limits apply to every thread, on top of the same values in config.toml.
func (d *daemon) limits() map[string]any {
	return map[string]any{"cwd": d.o.work, "sandbox": "read-only", "approvalPolicy": "never",
		"developerInstructions": instructions}
}

// open loads the saved thread into this app-server.
func (d *daemon) open(ctx context.Context, c *codex) (string, error) {
	id, err := d.saved(ctx, c)
	if err != nil || c.loaded == id {
		return id, err
	}
	params := d.limits()
	params["threadId"], params["excludeTurns"] = id, true
	var r threadReply
	if err := c.call(ctx, callLimit, "thread/resume", params, &r); err != nil {
		return "", err
	}
	if r.Thread.ID != id || r.Thread.Cwd != d.o.work {
		return "", failed
	}
	c.loaded = id
	return id, nil
}

func (d *daemon) create(ctx context.Context, c *codex) error {
	params := d.limits()
	params["ephemeral"] = false
	var r threadReply
	if err := c.call(ctx, callLimit, "thread/start", params, &r); err != nil {
		return err
	}
	id := r.Thread.ID
	if !uuid.MatchString(id) || r.Thread.Cwd != d.o.work || r.Thread.Ephemeral {
		return failed
	}
	// Codex writes a thread to disk once it has an item. This one is not a turn.
	err := c.call(ctx, callLimit, "thread/inject_items", map[string]any{"threadId": id, "items": []any{
		map[string]any{"type": "message", "role": "developer", "content": []any{
			map[string]any{"type": "input_text", "text": "The user started this conversation on their phone."}}},
	}}, nil)
	if err != nil {
		return err
	}
	if err := d.o.saveThread(id); err != nil {
		return err
	}
	if c.loaded != "" {
		c.request("thread/unsubscribe", map[string]any{"threadId": c.loaded})
	}
	c.loaded = id
	d.mu.Lock()
	d.thread, c.seen = id, id
	d.mu.Unlock()
	return nil
}

func (d *daemon) run(ctx context.Context, out *client, r request) error {
	c, err := d.connect(ctx, true)
	if err != nil {
		return err
	}
	switch r.Op {
	case "new":
		return d.create(ctx, c)
	case "send":
		in, err := c.signedIn(ctx)
		if err != nil {
			return err
		}
		if !in {
			return signedOut
		}
	}
	id, err := d.open(ctx, c)
	if err != nil {
		return err
	}
	switch r.Op {
	case "send":
		return c.turn(ctx, id, *r.Text, out.say)
	case "phone_status":
		state, err := c.phoneStatus(ctx, id)
		if err != nil {
			return err
		}
		return out.say(state)
	}
	return nil
}

var stateName = regexp.MustCompile(`^[a-z]{1,20}$`)

// phoneStatus calls the tool through Codex without a model. Only a reply of
// exactly {"state": one lowercase word} passes.
func (c *codex) phoneStatus(ctx context.Context, thread string) (string, error) {
	var r struct {
		Content []struct{ Type, Text string }
		IsError bool
	}
	err := c.call(ctx, phoneLimit, "mcpServer/tool/call", map[string]any{
		"threadId": thread, "server": "phone", "tool": "phone_status", "arguments": map[string]any{}}, &r)
	if err == error(stopped) {
		return "", err
	}
	if err != nil || r.IsError || len(r.Content) != 1 || r.Content[0].Type != "text" {
		return "", toolError
	}
	var fields map[string]string
	if json.Unmarshal([]byte(r.Content[0].Text), &fields) != nil || len(fields) != 1 ||
		!stateName.MatchString(fields["state"]) {
		return "", toolError
	}
	return fields["state"], nil
}
