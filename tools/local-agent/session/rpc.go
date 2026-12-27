package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"io"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	codexVersion = "0.180.0"
	maxMessage   = 32 << 20 // A tool result may carry a screenshot.
)

// code is the only failure detail that may leave this process.
type code string

func (c code) Error() string { return string(c) }

const (
	offline   = code("offline")
	signedOut = code("signed_out")
	noThread  = code("no_thread")
	busy      = code("busy")
	toolError = code("tool")
	stopped   = code("stopped")
	failed    = code("failed")
)

// rejected means the app-server answered with an error, as opposed to breaking.
type rejected struct{}

func (rejected) Error() string { return "rejected" }

type message struct {
	ID     json.RawMessage `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
	Result json.RawMessage `json:"result"`
	Error  json.RawMessage `json:"error"`
}

func present(raw json.RawMessage) bool { return len(raw) != 0 && string(raw) != "null" }

// sink receives notifications for the one operation that wants them.
type sink struct {
	events chan message
	done   chan struct{}
}

// codex is one app-server process.
type codex struct {
	cmd  *exec.Cmd
	in   io.WriteCloser
	dead chan struct{} // Closed when its output ends.
	gone chan struct{} // Closed when the process has been reaped.

	writeMu sync.Mutex

	mu      sync.Mutex // Guards the fields below.
	nextID  int
	waiting map[string]chan message
	sink    *sink

	auth   string // Identity of auth.json at launch. Guarded by daemon.serverMu.
	loaded string // Thread open in this process. Used by the active operation only.
	seen   string // Thread known to be readable. Guarded by daemon.mu.
}

func startCodex(path string, env []string, dir string) (*codex, error) {
	cmd := exec.Command(path, "app-server", "--strict-config", "--listen", "stdio://")
	cmd.Env, cmd.Dir = env, dir // Stderr is discarded, because it may quote content.
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, failed
	}
	out, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		return nil, failed
	}
	c := &codex{cmd: cmd, in: in, dead: make(chan struct{}), gone: make(chan struct{}),
		waiting: map[string]chan message{}}
	go c.read(out)
	return c, nil
}

func (c *codex) read(out io.Reader) {
	s := bufio.NewScanner(out)
	s.Buffer(make([]byte, 64<<10), maxMessage)
	for s.Scan() {
		if len(bytes.TrimSpace(s.Bytes())) == 0 {
			continue
		}
		var m message
		if json.Unmarshal(s.Bytes(), &m) != nil {
			break
		}
		c.dispatch(m)
	}
	close(c.dead)
	syscall.Kill(-c.cmd.Process.Pid, syscall.SIGTERM) // Covers a broken stream.
	timer := time.AfterFunc(5*time.Second, c.kill)
	io.Copy(io.Discard, out)
	c.cmd.Wait()
	timer.Stop()
	close(c.gone)
}

func (c *codex) dispatch(m message) {
	switch {
	case m.Method != "" && present(m.ID):
		// Codex wants approval, input or credentials. This client grants nothing.
		go c.write(map[string]any{"id": m.ID,
			"error": map[string]any{"code": -32601, "message": "unsupported"}})
	case m.Method != "":
		c.mu.Lock()
		to := c.sink
		c.mu.Unlock()
		if to != nil {
			select {
			case to.events <- m:
			case <-to.done:
			}
		}
	default:
		c.mu.Lock()
		reply := c.waiting[string(m.ID)]
		delete(c.waiting, string(m.ID))
		c.mu.Unlock()
		if reply != nil {
			reply <- m
		}
	}
}

func (c *codex) subscribe() *sink {
	s := &sink{events: make(chan message, 256), done: make(chan struct{})}
	c.mu.Lock()
	c.sink = s
	c.mu.Unlock()
	return s
}

func (c *codex) unsubscribe(s *sink) {
	c.mu.Lock()
	if c.sink == s {
		c.sink = nil
	}
	c.mu.Unlock()
	close(s.done)
}

func (c *codex) write(v any) {
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	c.in.Write(append(b, '\n')) // A failure shows up as dead or as a timeout.
}

// request sends one call. The channel is buffered, so it may be ignored.
func (c *codex) request(method string, params any) (id string, reply chan message) {
	reply = make(chan message, 1)
	c.mu.Lock()
	c.nextID++
	n := c.nextID
	id = strconv.Itoa(n)
	c.waiting[id] = reply
	c.mu.Unlock()
	go c.write(map[string]any{"id": n, "method": method, "params": params})
	return id, reply
}

func decode(m message, result any) error {
	if present(m.Error) {
		return rejected{}
	}
	if len(m.Result) == 0 || result != nil && json.Unmarshal(m.Result, result) != nil {
		return failed
	}
	return nil
}

func (c *codex) call(ctx context.Context, limit time.Duration, method string, params, result any) error {
	id, reply := c.request(method, params)
	timer := time.NewTimer(limit)
	defer timer.Stop()
	err := error(failed)
	select {
	case m := <-reply:
		return decode(m, result)
	case <-c.dead:
	case <-timer.C:
	case <-ctx.Done():
		err = stopped
	}
	c.mu.Lock()
	delete(c.waiting, id)
	c.mu.Unlock()
	return err
}

func (c *codex) initialize(ctx context.Context, limit time.Duration, home string) error {
	var r struct{ UserAgent, CodexHome string }
	err := c.call(ctx, limit, "initialize", map[string]any{
		"clientInfo": map[string]any{"name": "jesusos_assistant", "version": "1"},
	}, &r)
	if err != nil || !strings.Contains(r.UserAgent, "/"+codexVersion+" ") || r.CodexHome != home {
		return failed
	}
	c.write(map[string]any{"method": "initialized"})
	return nil
}

func (c *codex) alive() bool {
	select {
	case <-c.dead:
		return false
	default:
		return true
	}
}

func (c *codex) kill() { syscall.Kill(-c.cmd.Process.Pid, syscall.SIGKILL) }

// close ends the session as a client would, by closing its input.
func (c *codex) close() {
	c.in.Close()
	select {
	case <-c.gone:
	case <-time.After(10 * time.Second):
		select {
		case <-c.gone:
		default:
			c.kill()
			<-c.gone
		}
	}
}
