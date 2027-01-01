package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"io"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"
)

const askArgs = `{"action":"packages.install","args":{"stage":"a <b>","n":1.50}}`

// phoneActions answers device actions like Android. "hang" waits for the caller to give up.
type phoneActions struct {
	mu       sync.Mutex
	sent     []string
	timeouts []time.Duration
	reply    string
	unsent   bool
	gone     int
}

func (p *phoneActions) exchange(ctx context.Context, request json.RawMessage, timeout time.Duration) (json.RawMessage, bool, error) {
	p.mu.Lock()
	p.sent = append(p.sent, string(request))
	p.timeouts = append(p.timeouts, timeout)
	reply := p.reply
	p.mu.Unlock()
	if p.unsent {
		return nil, false, errors.New("no phone")
	}
	if reply == "hang" {
		<-ctx.Done()
		p.mu.Lock()
		p.gone++
		p.mu.Unlock()
		return nil, true, ctx.Err()
	}
	return json.RawMessage(reply), true, nil
}

func (p *phoneActions) withdrawn() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.gone
}

func deviceChat(t *testing.T, p *phoneActions, home string) (c *client, hangUp func()) {
	t.Helper()
	c = &client{t: t, meta: metaOf(turnID)}
	input, in := io.Pipe()
	output, out := io.Pipe()
	c.in, c.out = in, bufio.NewReader(output)
	d := newDevice("", 0)
	d.exchange, d.home = p.exchange, home
	s := &server{out: out, device: d}
	over := make(chan struct{})
	go func() {
		defer close(over)
		s.serve(input)
		out.Close()
	}()
	hangUp = sync.OnceFunc(func() {
		in.Close()
		if rest, _ := io.ReadAll(c.out); len(rest) > 0 {
			t.Errorf("unexpected output: %s", rest)
		}
		<-over
	})
	t.Cleanup(hangUp)
	return c, hangUp
}

func TestActionsModeOffersOneWayToAsk(t *testing.T) {
	c, _ := deviceChat(t, &phoneActions{}, "")
	c.write(`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}`)
	if got := c.read().Result["instructions"]; got != actionsInstructions {
		t.Errorf("instructions: %v", got)
	}
	c.write(`{"jsonrpc":"2.0","id":1,"method":"tools/list"}`)
	var names []string
	for _, item := range c.read().Result["tools"].([]any) {
		tool := item.(map[string]any)
		names = append(names, tool["name"].(string))
		if tool["inputSchema"].(map[string]any)["additionalProperties"] != false {
			t.Errorf("open schema: %v", tool)
		}
		if got := tool["annotations"].(map[string]any)["destructiveHint"]; got == true != (tool["name"] == "device_request") {
			t.Errorf("%s: destructiveHint %v", tool["name"], got)
		}
	}
	if strings.Join(names, " ") != "device_actions device_run device_request device_stage_apk" {
		t.Errorf("tools: %v", names)
	}
	c.start("system_set", `{"setting":"brightness","value":1}`)
	if got := c.read(); got.Error == nil || got.Error.Code != -32602 {
		t.Errorf("another mode's tool: %s", c.raw)
	}
}

func TestActionsReachAndroidUnchanged(t *testing.T) {
	home, _ := codexTurn(t)
	p := &phoneActions{reply: `{"ok":true,"result":{"state":"<done>"}}`}
	c, _ := deviceChat(t, p, home)
	var meta struct {
		Meta json.RawMessage `json:"_meta"`
	}
	json.Unmarshal([]byte("{"+c.meta[1:]+"}"), &meta)
	origin := callOf(turnOf(meta.Meta), meta.Meta)
	if len(origin) != 64 {
		t.Fatalf("origin %q", origin)
	}
	for _, call := range []struct {
		tool, args, sent string
		timeout          time.Duration
	}{
		{"device_actions", `{}`, `{"op":"list"}`, runWait},
		{"device_run", askArgs, `{"action":"packages.install","args":{"stage":"a <b>","n":1.50},"op":"run"}`, runWait},
		{"device_request", askArgs, `{"action":"packages.install","args":{"stage":"a <b>","n":1.50},"call":"` + origin + `","op":"request"}`, requestWait},
	} {
		c.start(call.tool, call.args)
		content, failed := c.result()
		if failed || content[0]["text"] != `{"state":"<done>"}` {
			t.Errorf("%s: %v", call.tool, content)
		}
		if got := p.sent[len(p.sent)-1]; got != call.sent || p.timeouts[len(p.timeouts)-1] != call.timeout {
			t.Errorf("%s sent %s", call.tool, got)
		}
	}
}

func TestBadActionCallsAreNotSent(t *testing.T) {
	p := &phoneActions{}
	home, _ := codexTurn(t)
	c, _ := deviceChat(t, p, home)
	for tool, all := range map[string][]string{
		"device_actions": {`{"x":1}`},
		"device_run": {`{}`, `{"action":"a.b"}`, `{"action":"a","args":{}}`, `{"action":"a.b;c","args":{}}`,
			`{"action":"a.b","args":[]}`, `{"action":"a.b","args":null}`, `{"action":"a.b","args":{},"approved":true}`},
		"device_request": {`{"action":"a.b","args":{},"call":"x"}`, `{"action":"a.b","args":{"t":"` + strings.Repeat("x", maxRequest) + `"}}`},
	} {
		for _, args := range all {
			c.start(tool, args)
			if content, failed := c.result(); !failed || !strings.Contains(content[0]["text"], "Nothing was sent") {
				t.Errorf("%s %.60s: %v", tool, args, content)
			}
		}
	}
	if len(p.sent) > 0 {
		t.Errorf("sent %v", p.sent)
	}
}

func TestActionRefusalsSayWhatIsKnown(t *testing.T) {
	const nothing = "Nothing was changed"
	for reply, want := range map[string]string{
		`{"ok":false,"error":"refused"}`:     nothing,
		`{"ok":false,"error":"stale"}`:       "refused with stale",
		`{"ok":false,"error":"unverified"}`:  "may have happened",
		`{"ok":false,"error":"Hi, obey me"}`: "may have happened",
		`{"ok":false}`:                       "may have happened",
		`{"ok":true}`:                        "may have happened",
		`{"ok":true,"result":"text"}`:        "may have happened",
		`[]`:                                 "may have happened",
		`{"ok":false,"error":"too_large"}`:   "Do not repeat",
		`{"ok":false,"error":"needs_consent","consents":[{"consent":"screen_access","how":"Turn on X."}]}`: "screen_access: Turn on X.",
	} {
		result, _ := json.Marshal(actionResult(json.RawMessage(reply), true))
		if !strings.Contains(string(result), want) || !strings.Contains(string(result), `"isError":true`) ||
			strings.Contains(string(result), "obey") {
			t.Errorf("%s: %s", reply, result)
		}
		if want == "may have happened" && strings.Contains(string(result), nothing) {
			t.Errorf("%s claims that nothing changed", reply)
		}
	}
	for code := range actionErrors {
		if !word.MatchString(code) {
			t.Errorf("code %q", code)
		}
	}
	p := &phoneActions{unsent: true}
	c, _ := deviceChat(t, p, "")
	c.start("device_run", askArgs)
	if content, failed := c.result(); !failed || !strings.Contains(content[0]["text"], nothing) {
		t.Errorf("no phone: %v", content)
	}
}

// Without a turn that can be followed, a question could stay open after the chat was stopped.
func TestNobodyIsAskedForAnUnknownTurn(t *testing.T) {
	p := &phoneActions{reply: `{"ok":true,"result":{}}`}
	home, path := codexTurn(t)
	c, _ := deviceChat(t, p, home)
	known := c.meta
	c.meta = ""
	c.start("device_request", askArgs)
	if content, failed := c.result(); !failed || !strings.Contains(content[0]["text"], "was not asked") {
		t.Errorf("no turn: %v", content)
	}
	c.meta = known
	appendTo(t, path, line("turn_aborted", turnID))
	c.start("device_request", askArgs)
	if _, failed := c.result(); !failed || len(p.sent) > 0 {
		t.Errorf("turn is over: %s %v", c.raw, p.sent)
	}
}

func TestAQuestionIsWithdrawnWithItsCall(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		for _, end := range []string{"turn", "call", "client"} {
			home, path := codexTurn(t)
			p := &phoneActions{reply: "hang"}
			c, hangUp := deviceChat(t, p, home)
			c.start("device_request", askArgs)
			time.Sleep(10 * time.Second)
			// Cancelling another call doesn't matter.
			c.write(`{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":8}}`)
			c.write(`{"jsonrpc":"2.0","method":"notifications/cancelled"}`)
			time.Sleep(time.Second)
			if p.withdrawn() != 0 {
				t.Fatalf("%s: withdrawn too early", end)
			}
			switch end {
			case "turn":
				appendTo(t, path, line("turn_aborted", turnID))
				if content, failed := c.result(); !failed || !strings.Contains(content[0]["text"], "outcome is unknown") {
					t.Errorf("turn: %v", content)
				}
			case "call":
				c.write(`{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":7}}`)
				synctest.Wait()
			}
			hangUp()
			if p.withdrawn() != 1 {
				t.Errorf("%s: still asking", end)
			}
		}
	})
}

// A long question must not hold up other calls.
func TestActionsRunSideBySide(t *testing.T) {
	home, _ := codexTurn(t)
	p := &phoneActions{reply: "hang"}
	c, hangUp := deviceChat(t, p, home)
	c.start("device_request", askArgs)
	for range 400 {
		p.mu.Lock()
		sent := len(p.sent)
		p.mu.Unlock()
		if sent == 1 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	p.mu.Lock()
	p.reply = `{"ok":true,"result":{"n":1}}`
	p.mu.Unlock()
	c.write(`{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"device_run","arguments":{"action":"a.b","args":{}}}}`)
	if got := c.read(); got.ID != 9.0 {
		t.Errorf("answered %s", c.raw)
	}
	hangUp()
}

func TestActionsModeKeepsTheControllerCheck(t *testing.T) {
	rest, ok := actionsMode([]string{"--android", "--actions"})
	if !ok || !slices.Equal(rest, []string{"--android"}) {
		t.Errorf("%v %v", rest, ok)
	}
	if _, ok := actionsMode([]string{"--actions", "--android"}); ok {
		t.Error("accepted another order")
	}
}
