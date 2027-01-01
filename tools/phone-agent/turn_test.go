package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"testing/synctest"
	"time"
)

const (
	threadID  = "01a2a46a-1433-77d0-af13-e4ab61bada7f"
	turnID    = "01a2a46a-145e-7833-8817-bc04ebc369f0"
	laterTurn = "01a2a46b-0000-7833-8817-bc04ebc369f0"
	day       = "sessions/2026/12/23/"
	rollout   = day + "rollout-2026-12-23T21-39-05-" + threadID
)

// metaOf is what Codex 0.180.0 adds to a call, apart from fields that are not used here.
func metaOf(id string) string {
	return `,"_meta":{"callId":"c","threadId":"` + threadID + `","x-codex-turn-metadata":{"turn_id":"` + id + `"}}`
}

// line is an event as Codex 0.180.0 writes it.
func line(kind, id string) string {
	return `{"timestamp":"2026-12-23T21:39:05.000Z","ordinal":3,"type":"event_msg","payload":{"type":"` + kind +
		`","root_turn_id":"` + id + `","turn_id":"` + id + `","last_agent_message":"Done"}}` + "\n"
}

func appendTo(t *testing.T, path, text string) {
	t.Helper()
	file, err := os.OpenFile(path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if err == nil {
		_, err = file.WriteString(text)
		file.Close()
	}
	if err != nil {
		t.Fatal(err)
	}
}

// codexTurn makes a Codex home in which turnID is running.
func codexTurn(t *testing.T) (home, path string) {
	t.Helper()
	home = t.TempDir()
	path = filepath.Join(home, rollout+".jsonl")
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	appendTo(t, path, line("task_started", laterTurn[:35]+"1")+line("task_complete", laterTurn[:35]+"1")+line("task_started", turnID))
	return home, path
}

func TestTheEndOfTheTurnCancelsTheRunBetweenCalls(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		for _, end := range []string{line("turn_aborted", turnID), line("task_complete", turnID), line("task_started", laterTurn), "removed", "truncated"} {
			home, path := codexTurn(t)
			p := newPhone()
			p.replies["cancel"] = []string{"", "stopped"} // A failed attempt is repeated.
			c, hangUp := chatIn(t, p, home)
			c.start("phone_start", startArgs)
			c.result()
			before := p.sent()
			appendTo(t, path, line("turn_aborted", laterTurn)+line("token_count", turnID)+
				`{"type":"response_item","payload":{"type":"message","text":"`+strings.ReplaceAll(strings.TrimSpace(line("turn_aborted", turnID)), `"`, `\"`)+`"}}`+"\n")
			time.Sleep(10 * time.Second)
			if p.sent() != before {
				t.Fatalf("cancelled during the turn: %s", p.sent())
			}
			switch end {
			case "removed":
				os.Remove(path)
			case "truncated":
				os.Truncate(path, 0)
			default:
				appendTo(t, path, end)
			}
			time.Sleep(turnEvery + turnRetry + time.Millisecond)
			if p.sent() != before+" cancel cancel" || p.grants[len(p.grants)-1] != p.grants[0] {
				t.Errorf("%.90s: %s", end, p.sent())
			}
			hangUp()
			if p.sent() != before+" cancel cancel" {
				t.Errorf("cancelled again: %s", p.sent())
			}
		}
	})
}

func TestTheEndOfTheTurnStopsACall(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		for _, during := range []string{"start", "observe", "act"} {
			home, path := codexTurn(t)
			p := newPhone()
			p.replies[during] = []string{"hang"}
			c, hangUp := chatIn(t, p, home)
			c.start("phone_start", startArgs)
			if during == "act" {
				c.result()
				c.start("phone_act", act(`"action":"back"`))
			}
			time.Sleep(2 * time.Second)
			appendTo(t, path, line("turn_aborted", turnID))
			c.result()
			time.Sleep(2 * time.Second)
			if !strings.HasSuffix(p.sent(), during+" cancel") {
				t.Errorf("%s: %s", during, p.sent())
			}
			hangUp()
		}
	})
}

func TestALaterTurnCannotContinueTheRun(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		for _, meta := range []string{"", metaOf(laterTurn)} {
			p := newPhone()
			c, _ := chat(t, p)
			c.start("phone_start", startArgs)
			c.result()
			before := p.sent()
			c.meta = meta
			c.start("phone_act", act(`"action":"back"`))
			if _, failed := c.result(); !failed || !strings.Contains(c.raw, "ended with the chat turn") {
				t.Error(c.raw)
			}
			if p.sent() != before+" cancel" {
				t.Error(p.sent())
			}
		}

		// A later turn can start its own run, which the old turn no longer affects.
		home, path := codexTurn(t)
		p := newPhone()
		c, _ := chatIn(t, p, home)
		c.start("phone_start", startArgs)
		c.result()
		appendTo(t, path, line("turn_aborted", turnID)+line("task_started", laterTurn))
		c.meta = metaOf(laterTurn)
		c.start("phone_start", startArgs)
		if content, failed := c.result(); failed || content[0]["text"] != launching {
			t.Fatal(c.raw)
		}
		time.Sleep(10 * time.Second)
		if strings.Count(p.sent(), "cancel") != 1 || strings.Count(p.sent(), "start") != 2 {
			t.Error(p.sent())
		}
		appendTo(t, path, line("task_complete", laterTurn))
		time.Sleep(time.Second)
		if !strings.HasSuffix(p.sent(), "observe cancel") || p.grants[len(p.grants)-1] == p.grants[0] {
			t.Error(p.sent())
		}
	})
}

// The phone may take a while to confirm that the earlier run has ended.
func TestACallWaitsWhileAnEarlierTurnEnds(t *testing.T) {
	for _, next := range []string{"runs", "is cancelled", "loses its client"} {
		t.Run(next, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				home, path := codexTurn(t)
				p := newPhone()
				c, hangUp := chatIn(t, p, home)
				c.start("phone_start", startArgs)
				c.result()
				p.mu.Lock()
				p.replies["cancel"] = []string{"hang", "stopped"}
				p.mu.Unlock()
				appendTo(t, path, line("turn_aborted", turnID)+line("task_started", laterTurn))
				time.Sleep(time.Second)
				before := p.sent()
				if !strings.HasSuffix(before, " cancel") {
					t.Fatal(before)
				}

				began := time.Now()
				c.meta = metaOf(laterTurn)
				c.start("phone_start", startArgs)
				synctest.Wait()
				if p.sent() != before {
					t.Error("did not wait:", p.sent())
				}
				// It holds the phone already, so another call is still refused.
				go io.WriteString(c.in, `{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"phone_apps","arguments":{}}}`+"\n")
				if reply := c.read(); reply.ID != 8.0 || !strings.Contains(c.raw, "Another phone call is still running") {
					t.Fatal(c.raw)
				}
				switch next {
				case "is cancelled":
					c.write(`{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":7}}`)
					time.Sleep(2 * cancelWait)
				case "loses its client":
					hangUp()
				default:
					if content, failed := c.result(); failed || content[0]["text"] != launching {
						t.Error(c.raw)
					}
					if waited := time.Since(began); waited >= cancelWait {
						t.Errorf("waited %s", waited)
					}
					if !strings.HasPrefix(p.sent(), before+" cancel start observe") {
						t.Error(p.sent())
					}
					return
				}
				// The earlier run is still given back, and nothing new starts.
				if p.sent() != before+" cancel" {
					t.Error(p.sent())
				}
			})
		})
	}
}

func TestNoStartWithoutATurnToFollow(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		home, path := codexTurn(t)
		for _, test := range []struct{ home, meta string }{
			{home, ""}, {home, `,"_meta":{"threadId":"` + threadID + `"}`}, {home, metaOf("*")}, {home, metaOf(laterTurn)},
			{t.TempDir(), metaOf(turnID)}, {"", metaOf(turnID)},
		} {
			p := newPhone()
			c, hangUp := chatIn(t, p, test.home)
			c.meta = test.meta
			c.start("phone_start", startArgs)
			if _, failed := c.result(); !failed || !strings.Contains(c.raw, "Nothing was started") {
				t.Error(c.raw)
			}
			hangUp()
			if p.sent() != "" {
				t.Error(p.sent())
			}
		}
		appendTo(t, path, line("turn_aborted", turnID))
		if _, err := followTurn(context.Background(), home, turn{threadID, turnID}); err == nil {
			t.Error("followed a turn that has ended")
		}
		// After a revert the thread continues in another file. Codex may still be writing it.
		time.AfterFunc(turnWait/2, func() { appendTo(t, filepath.Join(home, rollout+"_"+nextID+".jsonl"), line("task_started", laterTurn)) })
		l, err := followTurn(context.Background(), home, turn{threadID, laterTurn})
		if err != nil {
			t.Fatal(err)
		}
		l.file.Close()
	})
}

func TestLinesAreReadInPiecesAndCut(t *testing.T) {
	long := strings.Replace(line("task_complete", turnID), "Done", strings.Repeat("x", 3*maxPrefix), 1)
	text := line("task_started", turnID) + "not JSON \"event_msg\"\n" + strings.Repeat("y", 2*maxPrefix) + "\n" + long
	for _, size := range []int{1, 7, 64 << 10, len(text)} {
		l := &turnLog{id: turnID}
		for rest := text; rest != ""; {
			n := min(size, len(rest))
			if l.ended {
				t.Fatal("ended early")
			}
			l.feed([]byte(rest[:n]))
			rest = rest[n:]
		}
		if !l.started || !l.ended {
			t.Errorf("pieces of %d: %v %v", size, l.started, l.ended)
		}
	}
}

// TestMain lets TestRealCodex run this binary as the MCP server with a simulated phone.
func TestMain(m *testing.M) {
	if address := os.Getenv("SYSTEM_TEST_SOCKET"); address != "" { // For TestRealCodexSystem.
		s := &server{out: os.Stdout, system: newSystem(address, uint32(os.Getuid()))}
		s.serve(os.Stdin)
		return
	}
	if path := os.Getenv("PHONE_TEST_OPS"); path != "" {
		p := newPhone()
		var picture bytes.Buffer // Codex decodes images, so this one must be valid.
		png.Encode(&picture, image.NewGray(image.Rect(0, 0, 8, 8)))
		p.replies["act"] = []string{strings.Replace(opened, pixel, base64.StdEncoding.EncodeToString(picture.Bytes()), 1)}
		s := &server{wait: maxWait, out: os.Stdout, interactive: true, home: codexHome(),
			exchange: func(ctx context.Context, request json.RawMessage, grant string) (json.RawMessage, error) {
				reply, err := p.exchange(ctx, request, grant)
				if call := p.lastCall(); call != "" {
					os.WriteFile(path+".call", []byte(call), 0o600)
				}
				os.WriteFile(path, []byte(p.sent()), 0o600)
				return reply, err
			}}
		s.serve(os.Stdin)
		return
	}
	os.Exit(m.Run())
}

// TestRealCodex drives the app-server as T3 does: CODEX_BIN=/path/to/codex go test -run RealCodex
// The model is simulated and nothing leaves the machine.
func TestRealCodex(t *testing.T) {
	codex := os.Getenv("CODEX_BIN")
	if codex == "" {
		t.Skip("CODEX_BIN is not set")
	}
	for _, end := range []string{"interrupt", "complete", "error", "code mode"} {
		t.Run(end, func(t *testing.T) {
			ready, release := make(chan bool, 9), make(chan bool)
			listed, called := false, false
			// In code mode the model writes JavaScript that calls the tools.
			code, wantOps := end == "code mode", "apps start observe"
			script := func(id, source string) string {
				b, _ := json.Marshal(source)
				return `{"type":"custom_tool_call","id":"` + id + `","call_id":"` + id + `","name":"exec","input":` + string(b) + `}`
			}
			model := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				body, _ := io.ReadAll(r.Body)
				if !strings.HasSuffix(r.URL.Path, "/responses") {
					w.WriteHeader(http.StatusNotFound)
					return
				}
				item := `{"type":"message","role":"assistant","id":"m1","content":[{"type":"output_text","text":"Done"}]}`
				if !listed {
					if code {
						for _, want := range []string{"mcp__phone__phone_apps", "mcp__phone__phone_act", "imeEnter", "longPressAt", "insert", "start"} {
							if !strings.Contains(string(body), want) {
								t.Errorf("code mode was not offered %s", want)
							}
						}
					} else if !strings.Contains(string(body), `"name":"phone_apps"`) {
						t.Error("the model was not offered phone_apps")
					}
					listed = true
					item = `{"type":"function_call","id":"f0","call_id":"call0","namespace":"mcp__phone","name":"phone_apps","arguments":"{}"}`
					if code {
						item = script("call0", `text(await tools.mcp__phone__phone_apps({}))`)
					}
				} else if !called {
					if !strings.Contains(string(body), "org.example.notes") {
						t.Error("the model did not receive the app list")
					}
					called = true
					item = `{"type":"function_call","id":"f1","call_id":"call1","namespace":"mcp__phone","name":"phone_start","arguments":"{\"task\":\"` + contact + `\"}"}`
					if code {
						wantOps += " act act act act act"
						item = script("call1", `const first = await tools.mcp__phone__phone_start(`+startArgs+`);
text(first);
const id = JSON.parse(first.content[0].text).id;
await tools.mcp__phone__phone_act({id, action: "launch", app: "com.android.settings"});
await tools.mcp__phone__phone_act({id, action: "type", node: 0, text: "Hi 👩\\u200d💻\\nAna"});
await tools.mcp__phone__phone_act({id, action: "select", node: 0, start: 0, end: 2});
await tools.mcp__phone__phone_act({id, action: "insert", node: 0, text: ""});
const last = await tools.mcp__phone__phone_act({id, action: "wait"});
for (const part of last.content) part.type === "image" ? image(part) : text(part.text);`)
					}
				} else {
					if !strings.Contains(string(body), firstID) {
						t.Errorf("the start failed: %s", body[max(0, len(body)-1500):])
					}
					if code && (!strings.Contains(string(body), nextID) || !strings.Contains(string(body), `"type":"input_image"`)) {
						t.Errorf("code mode did not show the last screen: %s", body[max(0, strings.LastIndex(string(body), `"type":"custom_tool_call_output"`)):])
					}
					ready <- true
					select {
					case <-release:
					case <-r.Context().Done():
						return
					}
					if end == "error" {
						w.WriteHeader(http.StatusBadRequest)
						return
					}
				}
				w.Header().Set("Content-Type", "text/event-stream")
				io.WriteString(w, `data: {"type":"response.created","response":{"id":"r"}}`+"\n\n"+
					`data: {"type":"response.output_item.done","output_index":0,"item":`+item+"}\n\n"+
					`data: {"type":"response.completed","response":{"id":"r","usage":{"input_tokens":1,"output_tokens":1,"total_tokens":2}}}`+"\n\n")
			}))
			defer model.Close()

			home, self := t.TempDir(), os.Args[0]
			ops := filepath.Join(home, "ops")
			os.Mkdir(filepath.Join(home, ".codex"), 0o700)
			mode := "features.code_mode_only=" + strconv.FormatBool(code)
			cmd := exec.Command(codex, "app-server", "-c", mode, "-c", "features.code_mode="+strconv.FormatBool(code), "-c", "analytics.enabled=false", "-c", "check_for_update_on_startup=false",
				"-c", `model_providers.fake={name="fake",base_url="`+model.URL+`/v1",wire_api="responses",request_max_retries=0,stream_max_retries=0}`,
				"-c", `model_provider="fake"`, "-c", `model="gpt-5"`,
				"-c", `mcp_servers.phone={command="`+self+`",env={PHONE_TEST_OPS="`+ops+`"},default_tools_approval_mode="approve",tool_timeout_sec=55}`)
			cmd.Dir, cmd.Env = home, []string{"HOME=" + home, "PATH=" + os.Getenv("PATH"), "TMPDIR=" + home}
			in, _ := cmd.StdinPipe()
			out, _ := cmd.StdoutPipe()
			if err := cmd.Start(); err != nil {
				t.Fatal(err)
			}
			defer func() { in.Close(); cmd.Process.Kill(); cmd.Wait() }()
			watchdog := time.AfterFunc(time.Minute, func() { cmd.Process.Kill() })
			defer watchdog.Stop()
			type message struct {
				ID     int
				Method string
				Error  json.RawMessage
				Result struct {
					Thread, Turn struct{ ID string }
				}
				Params struct {
					TurnID string
					Item   struct{ ID, Type, Tool string }
				}
			}
			decoder, started := json.NewDecoder(out), ""
			await := func(match func(message) bool) message {
				t.Helper()
				for {
					var m message
					if err := decoder.Decode(&m); err != nil {
						t.Fatal(err)
					}
					if m.Method == "item/started" && m.Params.Item.Type == "mcpToolCall" && m.Params.Item.Tool == "phone_start" {
						started = callOf(turn{thread: "t", id: m.Params.TurnID}, json.RawMessage(`{"callId":"`+m.Params.Item.ID+`"}`))
					}
					if m.Error != nil && m.Method == "" {
						t.Fatalf("%s", m.Error)
					}
					if match(m) {
						return m
					}
				}
			}
			ask := func(id int, method, params string) message {
				t.Helper()
				b, _ := json.Marshal(map[string]any{"id": id, "method": method, "params": json.RawMessage(params)})
				in.Write(append(b, '\n'))
				return await(func(m message) bool { return m.Method == "" && m.ID == id })
			}
			ask(1, "initialize", `{"clientInfo":{"name":"test","version":"1"}}`)
			io.WriteString(in, `{"method":"initialized"}`+"\n")
			thread := ask(2, "thread/start", `{}`).Result.Thread.ID
			running := ask(3, "turn/start", `{"threadId":"`+thread+`","input":[{"type":"text","text":"List my available apps and add the contact"}]}`).Result.Turn.ID
			select {
			case <-ready:
			case <-time.After(40 * time.Second):
				t.Fatal("the model was not asked again")
			}
			time.Sleep(3 * turnEvery)
			if got, _ := os.ReadFile(ops); string(got) != wantOps {
				t.Fatalf("before the end: %s", got)
			}
			// T3 reads the item that the app-server reports here. It has to name the same call as Android gets.
			reported, _ := os.ReadFile(ops + ".call")
			for started == "" {
				await(func(m message) bool { return m.Method == "item/started" })
			}
			if string(reported) != started {
				t.Errorf("Android was told call %q, T3 %q", reported, started)
			}
			ended := time.Now()
			if end == "interrupt" {
				ask(4, "turn/interrupt", `{"threadId":"`+thread+`","turnId":"`+running+`"}`)
			} else {
				close(release)
			}
			// The app-server stays connected, so only the end of the turn can cancel.
			for time.Since(ended) < 5*time.Second {
				if got, _ := os.ReadFile(ops); strings.HasSuffix(string(got), wantOps+" cancel") {
					t.Logf("cancelled after %s", time.Since(ended))
					return
				}
				time.Sleep(20 * time.Millisecond)
			}
			t.Error("the run was not cancelled")
		})
	}
}
