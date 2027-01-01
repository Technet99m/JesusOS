package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf16"
	"unicode/utf8"
)

// The values below keep the field names, order and status changes recorded from T3 0.1.18.

type obj = map[string]any

func snap(seq int, more bool, runs, messages, items []any) obj {
	return obj{"kind": "snapshot", "snapshotSequence": seq, "hasMoreHistory": more, "projection": obj{
		"thread": obj{"id": "T"}, "runs": runs, "messages": messages, "turnItems": items, "visibleTurnItems": []any{}, "runtimeRequests": []any{}}}
}

func event(seq int, kind string, payload obj) obj {
	return obj{"kind": "event", "sequence": seq, "event": obj{"type": kind, "threadId": "T", "payload": payload}}
}

func runRow(id, prompt, status string) obj {
	return obj{"id": id, "threadId": "T", "userMessageId": prompt, "status": status}
}

func runEvent(seq int, id, prompt, status string) obj {
	return event(seq, "run.updated", runRow(id, prompt, status))
}

func messageRow(id, run, role, text string) obj {
	return obj{"id": id, "threadId": "T", "runId": run, "role": role, "text": text, "streaming": false}
}

func itemRow(id, run, kind, status string, ordinal int, extra obj) obj {
	row := obj{"id": id, "threadId": "T", "runId": run, "type": kind, "status": status, "ordinal": ordinal}
	for k, v := range extra {
		row[k] = v
	}
	return row
}

func answerRow(message, run, text string, ordinal int, streaming bool) obj {
	status := "completed"
	if streaming {
		status = "running"
	}
	return itemRow("item:"+message, run, "assistant_message", status, ordinal,
		obj{"messageId": message, "text": text, "streaming": streaming, "phase": "final_answer"})
}

func promptRow(message, run string, ordinal int) obj {
	return itemRow("item:"+message, run, "user_message", "completed", ordinal, obj{"messageId": message, "text": "prompt"})
}

func delta(seq int, id string, offset int, chunk string, done bool) obj {
	d := obj{"kind": "text-delta", "sequence": seq, "target": "turn-item", "id": id, "offset": offset, "chunk": chunk}
	if done {
		d["done"] = true
	}
	return d
}

func tryApply(t *testing.T, p *replyProjection, v any) (map[string]any, error) {
	t.Helper()
	raw, ok := v.(json.RawMessage)
	if !ok {
		var err error
		if raw, err = json.Marshal(v); err != nil {
			t.Fatal(err)
		}
	}
	return p.apply(raw)
}

func mustApply(t *testing.T, p *replyProjection, values ...any) map[string]any {
	t.Helper()
	var last map[string]any
	for _, v := range values {
		out, err := tryApply(t, p, v)
		if err != nil {
			t.Fatal(err)
		}
		if out != nil {
			last = out
		}
	}
	return last
}

func want(t *testing.T, got map[string]any, state, message, text string) {
	t.Helper()
	if got == nil {
		t.Fatalf("no change, want %s %q", state, text)
	}
	if got["state"] != state || got["messageId"] != message || got["text"] != text {
		t.Fatalf("got %v, want state %s, message %s, text %q", got, state, message, text)
	}
}

// started has prompt U running as run R at sequence 3.
func started(t *testing.T) *replyProjection {
	t.Helper()
	p := newReplyProjection("T", "U")
	if out := mustApply(t, p, snap(1, false, nil, nil, nil), obj{"kind": "synchronized", "eventLogId": "log"}); out != nil {
		t.Fatalf("reply before the prompt: %v", out)
	}
	out := mustApply(t, p, runEvent(2, "R", "U", "starting"), event(3, "turn-item.updated", promptRow("U", "R", 1)))
	want(t, out, "working", "", "")
	return p
}

func TestReplyProjectionStreamsOneTurn(t *testing.T) {
	p := started(t)
	tool := itemRow("tool", "R", "command_execution", "completed", 3, obj{"input": "TOOL-IN", "output": "TOOL-OUT"})
	thinking := itemRow("think", "R", "reasoning", "running", 2, obj{"text": "THINK", "streaming": true})
	if out := mustApply(t, p, event(4, "turn-item.updated", thinking), delta(5, "think", 5, "MORE", false)); out != nil {
		t.Fatalf("private work was reported: %v", out)
	}
	// The card names the step. What the tool returned stays in T3.
	shown, _ := json.Marshal(mustApply(t, p, event(6, "turn-item.updated", tool)))
	if !strings.Contains(string(shown), "TOOL-IN") || strings.Contains(string(shown), "TOOL-OUT") || strings.Contains(string(shown), "THINK") {
		t.Fatalf("step: %s", shown)
	}
	note := answerRow("C", "R", "Looking", 4, false)
	note["phase"] = "commentary"
	want(t, mustApply(t, p, event(7, "turn-item.updated", note)), "working", "C", "Looking")
	want(t, mustApply(t, p, event(8, "turn-item.updated", answerRow("A", "R", "Hi 😀", 5, true))), "working", "A", "Hi 😀")
	// The offset counts the emoji as two.
	want(t, mustApply(t, p, delta(9, "item:A", 5, " there", false)), "working", "A", "Hi 😀 there")
	if out := mustApply(t, p, delta(9, "item:A", 5, " there", false)); out != nil {
		t.Fatalf("repeated value changed the reply: %v", out)
	}
	mustApply(t, p, event(10, "message.updated", messageRow("A", "R", "assistant", "Hi 😀 there.")), delta(11, "item:A", 11, ".", true))
	out := mustApply(t, p, runEvent(12, "R", "U", "completed"))
	want(t, out, "complete", "A", "Hi 😀 there.")
	if out["finalMessageId"] != "A" || out["threadId"] != "T" || out["turnId"] != "R" || out["truncated"] != false {
		t.Fatalf("final reply: %v", out)
	}
	if out := mustApply(t, p, runEvent(13, "R", "U", "completed")); out != nil {
		t.Fatalf("second completion was reported: %v", out)
	}
}

func TestReplyProjectionResultIsACopy(t *testing.T) {
	p := newReplyProjection("T", "U")
	out := mustApply(t, p, snap(1, false, []any{runRow("R", "U", "running")}, nil, nil))
	out["seq"], out["environmentId"] = 1, "E"
	if again := mustApply(t, p, runEvent(2, "R", "U", "running")); again != nil {
		t.Fatalf("unchanged reply was reported again: %v", again)
	}
}

func TestReplyProjectionIgnoresOtherTurnsAndThreads(t *testing.T) {
	p := started(t)
	foreign := runEvent(6, "R", "U", "failed")
	foreign["event"].(obj)["threadId"] = "OTHER"
	if out := mustApply(t, p,
		runEvent(4, "R0", "U0", "running"),
		event(5, "turn-item.updated", answerRow("A0", "R0", "other turn", 9, true)),
		foreign,
		delta(7, "item:A0", 10, "!", true),
		event(8, "turn-item.updated", itemRow("w", "R0", "approval_request", "waiting", 10, obj{"requestId": "q"})),
		event(9, "something.new", obj{"id": 7}),
		obj{"kind": "new-kind"},
	); out != nil {
		t.Fatalf("another turn was reported: %v", out)
	}
	other := snap(20, false, nil, nil, nil)
	other["projection"].(obj)["thread"] = obj{"id": "OTHER"}
	if out, err := tryApply(t, p, other); err == nil || out != nil {
		t.Fatalf("another thread's snapshot: %v %v", out, err)
	}
}

func TestReplyProjectionSkipsInheritedRows(t *testing.T) {
	s := snap(5, false, []any{runRow("R", "U", "completed")}, nil, nil)
	s["projection"].(obj)["visibleTurnItems"] = []any{
		obj{"visibility": "inherited", "sourceThreadId": "PARENT", "item": answerRow("P", "R", "inherited", 9, false)},
		obj{"visibility": "local", "sourceThreadId": "T", "item": answerRow("A", "R", "mine", 2, false)},
	}
	want(t, mustApply(t, newReplyProjection("T", "U"), s), "complete", "A", "mine")
}

func TestReplyProjectionWaits(t *testing.T) {
	for kind, name := range map[string]string{"approval_request": "approval", "user_input_request": "user_step", "secret_request": "user_step"} {
		p := started(t)
		wait := func(status string) obj {
			return itemRow("w", "R", kind, status, 2, obj{"requestId": "q", "prompt": "SECRET"})
		}
		out := mustApply(t, p, event(4, "turn-item.updated", wait("waiting")), event(5, "runtime-request.updated", obj{"id": "q", "status": "pending"}))
		want(t, out, "waiting", "", "")
		if out["kind"] != name {
			t.Fatalf("%s kind: %v", kind, out)
		}
		out = mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
		want(t, out, "working", "", "")
		if _, ok := out["kind"]; ok {
			t.Fatalf("kind stayed: %v", out)
		}
		if out := mustApply(t, p, event(7, "turn-item.updated", wait("completed"))); out != nil {
			t.Fatalf("answered request changed the reply: %v", out)
		}
	}
}

func TestReplyProjectionEndStates(t *testing.T) {
	for status, state := range map[string]string{"interrupted": "interrupted", "cancelled": "interrupted", "rolled_back": "interrupted", "failed": "failed"} {
		p := started(t)
		mustApply(t, p, event(4, "turn-item.updated", answerRow("A", "R", "part", 2, false)))
		out := mustApply(t, p, runEvent(5, "R", "U", status))
		want(t, out, state, "A", "part")
		if _, ok := out["finalMessageId"]; ok {
			t.Fatalf("%s has a final message: %v", status, out)
		}
	}
	p := started(t)
	want(t, mustApply(t, p, event(4, "thread.deleted", obj{"id": "T"})), "interrupted", "", "")
}

func TestReplyProjectionQueuedThenPromoted(t *testing.T) {
	p := newReplyProjection("T", "U")
	mustApply(t, p, snap(1, false, []any{runRow("R1", "U1", "running")}, nil, []any{promptRow("U1", "R1", 1), answerRow("A1", "R1", "before", 2, true)}))
	want(t, mustApply(t, p, runEvent(2, "R2", "U", "queued"), event(3, "message.updated", messageRow("U", "R2", "user", "prompt"))), "queued", "", "")
	// One Chunk: its last result is the prompt's new place in the running turn.
	out := mustApply(t, p, runEvent(4, "R2", "U", "cancelled"),
		event(5, "message.updated", messageRow("U", "R1", "user", "prompt")), event(6, "turn-item.updated", promptRow("U", "R1", 3)))
	want(t, out, "working", "", "")
	if out["turnId"] != "R1" || out["promptId"] != "U" {
		t.Fatalf("turn after promotion: %v", out)
	}
	if out := mustApply(t, p, runEvent(7, "R2", "U", "cancelled"), delta(8, "item:A1", 6, " more", true)); out != nil {
		t.Fatalf("text from before the prompt was reported: %v", out)
	}
	want(t, mustApply(t, p, event(9, "turn-item.updated", answerRow("A2", "R1", "after", 4, false)), runEvent(10, "R1", "U1", "completed")), "complete", "A2", "after")
}

func TestReplyProjectionSteerAnsweredInTheSameMessage(t *testing.T) {
	p := newReplyProjection("T", "U")
	mustApply(t, p, snap(1, false, []any{runRow("R", "U1", "running")}, nil,
		[]any{answerRow("A", "R", "Long 1.", 2, false), promptRow("U", "R", 3)}))
	// T3 restarts the item's text after a steer, then sends all of it.
	mustApply(t, p, event(2, "turn-item.updated", answerRow("A", "R", "Long 4.", 2, true)), event(3, "turn-item.updated", answerRow("A", "R", "Long 1. Long 4.", 2, false)))
	want(t, mustApply(t, p, runEvent(4, "R", "U1", "completed")), "complete", "A", "Long 1. Long 4.")
}

func TestReplyProjectionResume(t *testing.T) {
	p := newReplyProjection("T", "U")
	first := p.payload()
	if _, ok := first["afterSequence"]; ok || first["threadId"] != "T" || first["acceptTextDeltas"] != true || first["acceptBoundedSnapshot"] != true {
		t.Fatalf("first payload: %v", first)
	}
	p = started(t)
	mustApply(t, p, event(4, "turn-item.updated", answerRow("A", "R", "one", 2, true)))
	if r := p.payload(); r["afterSequence"] != int64(4) || r["eventLogId"] != "log" {
		t.Fatalf("resume payload: %v", r)
	}
	for i := range replyDeltaRetries {
		if p.payload()["acceptTextDeltas"] != true {
			t.Fatalf("deltas given up after %d errors", i)
		}
		if out, err := tryApply(t, p, delta(6, "item:A", 99, "x", false)); err == nil || out != nil {
			t.Fatalf("gap was accepted: %v", out)
		}
	}
	if r := p.payload(); r["afterSequence"] != int64(4) || r["acceptTextDeltas"] != false {
		t.Fatalf("payload after gaps: %v", r)
	}
	// The replay carries full records, and T3 omits an unchanged log ID.
	want(t, mustApply(t, p, event(6, "turn-item.updated", answerRow("A", "R", "one two", 2, true)), obj{"kind": "synchronized"}), "working", "A", "one two")
	if p.payload()["eventLogId"] != "log" {
		t.Fatal("log ID was lost")
	}
	// A restored server can answer with a snapshot from an earlier position.
	mustApply(t, p, snap(2, false, []any{runRow("R", "U", "running")}, nil, nil), obj{"kind": "synchronized", "eventLogId": "log2"})
	if r := p.payload(); r["afterSequence"] != int64(2) || r["eventLogId"] != "log2" {
		t.Fatalf("payload after a new log: %v", r)
	}
}

func TestReplyProjectionBadValuesAskForASnapshot(t *testing.T) {
	for name, v := range map[string]any{
		"not json":        json.RawMessage(`{"kind":`),
		"no sequence":     obj{"kind": "event", "event": obj{"type": "x", "threadId": "T"}},
		"no event":        obj{"kind": "event", "sequence": 9},
		"bad run":         event(9, "run.updated", obj{"id": 5}),
		"bad text":        event(9, "turn-item.updated", itemRow("i", "R", "assistant_message", "running", 5, obj{"text": 5, "messageId": "A"})),
		"empty snapshot":  obj{"kind": "snapshot", "snapshotSequence": 9},
		"snapshot no seq": obj{"kind": "snapshot", "projection": obj{"thread": obj{"id": "T"}}},
	} {
		p := started(t)
		if out, err := tryApply(t, p, v); err == nil || out != nil {
			t.Errorf("%s: %v %v", name, out, err)
		}
		if _, ok := p.payload()["afterSequence"]; ok {
			t.Errorf("%s: resumes at the bad value", name)
		}
	}
	if _, err := tryApply(t, newReplyProjection("T", "U"), runEvent(1, "R", "U", "running")); err == nil {
		t.Error("event before a snapshot was accepted")
	}
}

func TestReplyProjectionTurnOutsideTheWindow(t *testing.T) {
	p := started(t)
	if out, err := tryApply(t, p, snap(50, true, nil, nil, nil)); err == nil || out != nil {
		t.Fatalf("missing turn: %v %v", out, err)
	}
	r := p.payload()
	if _, ok := r["acceptBoundedSnapshot"]; ok || r["afterSequence"] != nil {
		t.Fatalf("payload for the whole thread: %v", r)
	}
	want(t, mustApply(t, p, snap(51, false, []any{runRow("R", "U", "completed")}, nil, []any{answerRow("A", "R", "old", 2, false)})), "complete", "A", "old")

	p = started(t)
	tryApply(t, p, snap(50, true, nil, nil, nil))
	want(t, mustApply(t, p, snap(51, false, nil, nil, nil)), "interrupted", "", "")
}

func TestReplyProjectionMessageWithoutItsItem(t *testing.T) {
	p := newReplyProjection("T", "U")
	want(t, mustApply(t, p, snap(5, true, []any{runRow("R", "U", "completed")},
		[]any{messageRow("A1", "R", "assistant", "one"), messageRow("A2", "R", "assistant", "two")}, nil)), "complete", "A2", "two")
}

func TestReplyProjectionLimitsText(t *testing.T) {
	p := started(t)
	part := strings.Repeat("é😀x", 5000) // 7 bytes and 4 units each
	mustApply(t, p, event(4, "turn-item.updated", answerRow("A", "R", part, 2, true)))
	var out map[string]any
	for i := 1; i < 4; i++ {
		if next := mustApply(t, p, delta(4+i, "item:A", i*20000, part, i == 3)); next != nil {
			out = next
		}
	}
	text := out["text"].(string)
	if out["truncated"] != true || len(text) > replyTextLimit || len(text) < replyTextLimit-3 || !utf8.ValidString(text) || !strings.HasPrefix(strings.Repeat(part, 4), text) {
		t.Fatalf("truncated %v, %d bytes", out["truncated"], len(text))
	}
	if n := len(p.items["item:A"].text.units); n > replyTextLimit+1 {
		t.Fatalf("%d units stored", n)
	}
	exact := strings.Repeat("a", replyTextLimit)
	p = started(t)
	if out := mustApply(t, p, event(4, "turn-item.updated", answerRow("A", "R", exact, 2, true))); out["truncated"] != false || out["text"] != exact {
		t.Fatal("a reply of exactly the limit was cut")
	}
	if out := mustApply(t, p, delta(5, "item:A", replyTextLimit, "a", true)); out["truncated"] != true || out["text"] != exact {
		t.Fatal("a reply over the limit was not cut")
	}
}

func TestReplyProjectionJoinsSplitCharacters(t *testing.T) {
	p := started(t)
	mustApply(t, p, event(4, "turn-item.updated", answerRow("A", "R", "a", 2, true)))
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	if out := mustApply(t, p, raw(`{"kind":"text-delta","sequence":5,"target":"turn-item","id":"item:A","offset":1,"chunk":"\ud83d"}`)); out != nil {
		t.Fatalf("half a character was shown: %v", out)
	}
	want(t, mustApply(t, p, raw(`{"kind":"text-delta","sequence":6,"target":"turn-item","id":"item:A","offset":2,"chunk":"\ude00\n\"\\\/é"}`)), "working", "A", "a😀\n\"\\/é")
}

func TestReplyProjectionMirroredMessageDelta(t *testing.T) {
	p := started(t)
	m := messageRow("A", "R", "assistant", "one")
	m["streaming"] = true
	mustApply(t, p, event(4, "message.updated", m), event(5, "turn-item.updated", answerRow("A", "R", "one", 2, true)))
	d := delta(6, "A", 3, " two", true)
	d["target"], d["mirrorItemId"] = "message", "item:A"
	want(t, mustApply(t, p, d), "working", "A", "one two")
}

func TestReplyProjectionStaysSmall(t *testing.T) {
	p := started(t)
	for i := range 2000 {
		id := fmt.Sprintf("other-%d", i)
		mustApply(t, p, runEvent(4+4*i, id, "other", "completed"), event(5+4*i, "message.updated", messageRow(id, id, "assistant", "x")),
			event(6+4*i, "turn-item.updated", answerRow(id, id, "x", 9, false)), event(7+4*i, "runtime-request.updated", obj{"id": id, "status": "resolved"}))
	}
	if n := len(p.runs) + len(p.messages) + len(p.items) + len(p.requests); n > 1 {
		t.Fatalf("%d records kept", n)
	}
}

// TestReplyProjectionRecordedFrames replays recordings from a disposable T3 when T3_FRAMES names their directory.
func TestReplyProjectionRecordedFrames(t *testing.T) {
	dir := os.Getenv("T3_FRAMES")
	if dir == "" {
		t.Skip("T3_FRAMES is not set")
	}
	files, _ := filepath.Glob(filepath.Join(dir, "*.json"))
	if len(files) == 0 {
		t.Fatal("no recordings")
	}
	for _, file := range files {
		raw, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		var f struct {
			ThreadID, MessageID, First, Active, Cancelled string
			Chunks, Replay                                [][]json.RawMessage
		}
		if err := json.Unmarshal(raw, &f); err != nil {
			t.Fatal(err)
		}
		name := strings.TrimSuffix(filepath.Base(file), ".json")
		for role, prompt := range map[string]string{"main": f.MessageID, "first": f.First, "active": f.Active, "cancelled": f.Cancelled} {
			if prompt == "" {
				continue
			}
			t.Run(name+"/"+role, func(t *testing.T) {
				p, states := newReplyProjection(f.ThreadID, prompt), []string{}
				var last map[string]any
				for _, chunk := range append(f.Chunks, f.Replay...) {
					var out map[string]any
					for _, v := range chunk {
						if next, err := p.apply(v); err != nil {
							t.Fatal(err)
						} else if next != nil {
							out = next
						}
					}
					if out == nil {
						continue
					}
					last = out
					encoded, _ := json.Marshal(out)
					if s := string(encoded); strings.Contains(s, "TOOL-") || strings.Contains(s, "APPROVE-MARK") {
						t.Fatal("tool content was exposed")
					}
					state := out["state"].(string)
					if k, ok := out["kind"].(string); ok {
						state += ":" + k
					}
					if len(states) == 0 || states[len(states)-1] != state {
						states = append(states, state)
					}
				}
				end := map[string]string{"interrupt": "interrupted", "fail": "failed"}[name]
				if role == "cancelled" {
					end = "interrupted"
				} else if end == "" {
					end = "complete"
				}
				if last == nil || last["state"] != end {
					t.Fatalf("ended as %v, want %s", last, end)
				}
				text := last["text"].(string)
				if role != "cancelled" && text == "" {
					t.Fatal("no text")
				}
				t.Logf("%v, %d units, truncated %v, ends %q", states, len(utf16.Encode([]rune(text))), last["truncated"], text[max(0, len(text)-24):])
			})
		}
	}
}

func TestAttachPromotedPrompt(t *testing.T) {
	for _, test := range []struct {
		previous, role, thread, run string
		ok                          bool
	}{
		{"R2", "user", "T", "R1", true}, {"R1", "user", "T", "R1", true},
		{"R3", "user", "T", "R1", false}, {"R1", "assistant", "T", "R1", false},
		{"R1", "user", "other", "R1", false}, {"R1", "user", "T", "missing", false},
	} {
		msg := messageRow("U", test.run, test.role, "test")
		msg["threadId"] = test.thread
		raw, _ := json.Marshal(snap(6, false, []any{runRow("R1", "U1", "running"), runRow("R2", "U", "cancelled")}, []any{msg}, nil))
		r := cardRequest{Attach: true, ThreadID: "T", MessageID: "U", TurnID: test.previous}
		p := newReplyProjection("T", "U")
		err := bindPrompt(&r, p, raw)
		if (err == nil) != test.ok {
			t.Fatalf("unexpected binding for %+v", test)
		}
		if test.ok {
			out := mustApply(t, p, json.RawMessage(raw))
			if r.TurnID != "R1" || out["turnId"] != "R1" || out["promptId"] != "U" {
				t.Fatalf("lost promotion: %v", out)
			}
		}
	}
}

func TestMappedPromotionRequiresOriginalQueue(t *testing.T) {
	s := peerState{Prompts: []peerPrompt{{Thread: "T", Client: "client", Prompt: "U", Run: "R2"}}}
	for _, status := range []string{"cancelled", "running"} {
		r := cardRequest{Attach: true, ThreadID: "T", MessageID: "client", TurnID: "R1"}
		if err := s.resolve(&r); err != nil {
			t.Fatal(err)
		}
		raw, _ := json.Marshal(snap(7, false, []any{runRow("R1", "U1", "running"), runRow("R2", "U", status)}, nil, []any{promptRow("U", "R1", 2)}))
		if err := bindPrompt(&r, newReplyProjection("T", r.MessageID), raw); (err == nil) != (status == "cancelled") {
			t.Fatal("bad promotion from", status)
		}
	}
}
