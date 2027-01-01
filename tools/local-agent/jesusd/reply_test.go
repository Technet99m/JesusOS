package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"image"
	"image/jpeg"
	"io"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

func cardLine(t *testing.T, r cardRequest) []byte {
	t.Helper()
	data, err := json.Marshal(map[string]any{"operation": "reply", "reply": r})
	if err != nil {
		t.Fatal(err)
	}
	return append(data, '\n')
}
func testCard() cardRequest {
	return cardRequest{EnvironmentID: "local", CommandID: "ee777b34-240b-4c04-9064-03a9396e5ac5", MessageID: "a1ba936b-a99a-44de-97fa-a1ca13f19059", Text: "Draft a reply to this"}
}
func testPicture(t *testing.T) []byte {
	var b bytes.Buffer
	if err := jpeg.Encode(&b, image.NewRGBA(image.Rect(0, 0, 24, 24)), nil); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}
func TestCardRequest(t *testing.T) {
	r := testCard()
	if _, ok := parseReply(cardLine(t, r)); !ok {
		t.Fatal("valid request")
	}
	r.QuickTitle = "Ask about this picture"
	r.Context = &replyContext{App: "Draft Box", Picture: testPicture(t)}
	if _, ok := parseReply(cardLine(t, r)); !ok {
		t.Fatal("photo")
	}
	for _, bad := range []func(*cardRequest){
		func(r *cardRequest) { r.Text = " " }, func(r *cardRequest) { r.CommandID = "x" }, func(r *cardRequest) { r.MessageID = "" }, func(r *cardRequest) { r.ThreadID = "../threads" }, func(r *cardRequest) { r.EnvironmentID = "https://machine" }, func(r *cardRequest) { r.Attach = true }, func(r *cardRequest) { r.Context = &replyContext{Picture: []byte("bad")} },
	} {
		c := r
		bad(&c)
		if _, ok := parseReply(cardLine(t, c)); ok {
			t.Error("accepted invalid card")
		}
	}
}

// Run with an isolated T3 0.1.18 and a disposable streaming provider only.
// No provider configuration or login is imported from the host.
func TestCardRealServer(t *testing.T) {
	provider := os.Getenv("JESUSD_REPLY_FIXTURE")
	if provider == "" {
		t.Skip("needs JESUSD_REPLY_FIXTURE")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 || ifs[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("loopback-only namespace required")
	}
	d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	cfg, _ := json.Marshal(map[string]any{"enableProviderUpdateChecks": false, "defaultRuntimeMode": "approval-required", "providers": map[string]any{"codex": map[string]string{"binaryPath": provider}}})
	if err := publish(filepath.Join(d.base, "userdata/settings.json"), cfg); err != nil {
		t.Fatal(err)
	}
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	defer d.stop()
	if err := d.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
	s := newService(anyone, d.call)
	s.stream = d.streamReply
	dial := listen(t, s)
	run := func(r cardRequest, stop bool) map[string]any {
		c := dial()
		defer c.Close()
		c.SetDeadline(time.Now().Add(7 * time.Minute))
		if _, err := c.Write(cardLine(t, r)); err != nil {
			t.Fatal(err)
		}
		dec := json.NewDecoder(c)
		var prior float64
		for {
			var m map[string]any
			if err := dec.Decode(&m); err != nil {
				t.Fatal(err)
			}
			seq, ok := m["seq"].(float64)
			if !ok || seq <= prior {
				t.Fatalf("invalid sequence, error=%v", m["error"])
			}
			prior = seq
			text, _ := m["text"].(string)
			t.Logf("seq %.0f state %v bytes %d reason %v accepted %v", seq, m["state"], len(text), m["reason"], m["accepted"])
			if terminalReply(m) {
				if m["state"] == "failed" {
					t.Fatal("reply failed")
				}
				return m
			}
			if stop && len(text) > 0 {
				if _, err := io.WriteString(c, "{\"operation\":\"cancel\"}\n"); err != nil {
					t.Fatal(err)
				}
				stop = false
			}
		}
	}
	r := testCard()
	r.ModelSelection = fixtureModel(t, d, "")
	r.QuickTitle = "Ask about this picture"
	r.Context = &replyContext{App: "Draft Box", Picture: testPicture(t)}
	slow := os.Getenv("JESUSD_SLOW") == "1"
	if slow {
		r.Text = "SlowStudio906"
	}
	start := time.Now()
	for _, choice := range []cardModel{
		{"codex", "no-such-fixture-model", nil},
		{"codex", "studio-vision", &modelOptions{"unlisted"}},
	} {
		unavailable := testCard()
		unavailable.ModelSelection = &choice
		c := dial()
		c.SetDeadline(time.Now().Add(20 * time.Second))
		if _, err := c.Write(cardLine(t, unavailable)); err != nil {
			t.Fatal(err)
		}
		var failed struct {
			Accepted         *bool
			Reason, ThreadID string
		}
		if json.NewDecoder(c).Decode(&failed) != nil || failed.Accepted == nil || *failed.Accepted || failed.ThreadID != "" || failed.Reason != "model_unavailable" {
			t.Fatalf("unavailable selection accepted: %+v", choice)
		}
		c.Close()
	}
	first := run(r, false)
	if slow && (time.Since(start) < 5*time.Minute || strings.Count(first["text"].(string), "LabPulse Studio ") != 33 || first["seq"].(float64) < 33) {
		t.Fatal("incomplete slow stream")
	}
	if first["state"] != "complete" || first["text"] == "" {
		t.Fatal("missing reply")
	}
	again := run(r, false)
	if again["turnId"] != first["turnId"] || again["threadId"] != first["threadId"] || again["text"] != first["text"] {
		t.Fatal("dispatch replay changed result")
	}
	r.ThreadID = first["threadId"].(string)
	checkModel(t, d, r.ThreadID)
	checkAccess(t, d, r.ThreadID, "full-access", "mcp_elicitations/dangerFullAccess")
	r.ModelSelection = nil
	r.QuickTitle = ""
	attached := run(cardRequest{Attach: true, EnvironmentID: "local", ThreadID: r.ThreadID, TurnID: first["turnId"].(string)}, false)
	if attached["text"] != first["text"] {
		t.Fatal("attach changed result")
	}
	var history struct {
		Chats []struct {
			ThreadID string
			Finished bool
		}
	}
	if json.Unmarshal(d.quick(context.Background(), ""), &history) != nil || len(history.Chats) != 1 || history.Chats[0].ThreadID != r.ThreadID || !history.Chats[0].Finished {
		t.Fatalf("expected a single completed Quick Chat: %+v", history.Chats)
	}
	r.Text = "Make it shorter"
	r.Context = nil
	r.CommandID = strings.Replace(r.CommandID, "ee", "aa", 1)
	r.MessageID = strings.Replace(r.MessageID, "a1", "b1", 1)
	next := run(r, true)
	checkModel(t, d, r.ThreadID)
	if next["turnId"] == first["turnId"] || next["state"] != "interrupted" {
		t.Fatal("wrong run interrupted")
	}
}

// The steps of a run, a command that needs approval and a question, answered from the card.
func TestCardAskRealServer(t *testing.T) {
	provider := os.Getenv("JESUSD_REPLY_FIXTURE")
	if provider == "" {
		t.Skip("needs JESUSD_REPLY_FIXTURE")
	}
	d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	cfg, _ := json.Marshal(map[string]any{"enableProviderUpdateChecks": false, "defaultRuntimeMode": "approval-required", "providers": map[string]any{"codex": map[string]string{"binaryPath": provider}}})
	if err := publish(filepath.Join(d.base, "userdata/settings.json"), cfg); err != nil {
		t.Fatal(err)
	}
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	defer d.stop()
	if err := d.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
	s := newService(anyone, d.call)
	s.stream = d.streamReply
	dial := listen(t, s)
	type snapshot struct {
		State, Text, ThreadID, TurnID, Reason string
		Steps                                 []replyStep
		Ask                                   *replyAsk
		Answerable                            bool
		Answers                               []answerStatus
	}
	// A thread made before, in T3's own default mode. The card never raises it, so it still asks.
	thread := "older-thread"
	api, release, err := d.replyAPI(t.Context(), "orchestration:read", "orchestration:operate")
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	var shell struct {
		Projects []struct{ ID, WorkspaceRoot string }
	}
	if err := api.get(t.Context(), "/api/orchestration/shell", &shell); err != nil || len(shell.Projects) != 1 {
		t.Fatal("one project expected", err)
	}
	if err := api.dispatch(t.Context(), map[string]any{"type": "thread.create", "commandId": "older-create", "threadId": thread, "projectId": shell.Projects[0].ID, "title": "Older", "modelSelection": *fixtureModel(t, d, ""),
		"runtimeMode": "approval-required", "interactionMode": "default", "branch": nil, "worktreePath": nil, "createdBy": "user", "creationSource": "web"}); err != nil {
		t.Fatal(err)
	}
	for i, decision := range []string{"accept", "decline"} {
		r := testCard()
		r.CommandID = fmt.Sprintf("ee777b34-240b-4c04-9064-03a9396e5a%02d", i)
		r.MessageID = fmt.Sprintf("a1ba936b-a99a-44de-97fa-a1ca13f190%02d", i)
		r.Text, r.ThreadID = "StudioAsk417", thread
		c := dial()
		c.SetDeadline(time.Now().Add(time.Minute))
		if _, err := c.Write(cardLine(t, r)); err != nil {
			t.Fatal(err)
		}
		dec := json.NewDecoder(c)
		answered := map[string]bool{}
		var m snapshot
		for {
			var raw json.RawMessage
			if err := dec.Decode(&raw); err != nil {
				t.Fatal(err)
			}
			if bytes.Contains(raw, []byte("private output")) {
				t.Fatal("command output reached the card")
			}
			m = snapshot{}
			if err := json.Unmarshal(raw, &m); err != nil {
				t.Fatal(err)
			}
			t.Logf("state %s reason %q steps %v ask %+v answers %+v", m.State, m.Reason, m.Steps, m.Ask, m.Answers)
			if m.State == "failed" {
				t.Fatal("reply failed")
			}
			if m.State == "complete" {
				break
			}
			if m.Ask == nil || !m.Answerable || answered[m.Ask.ID] {
				continue
			}
			answer := map[string]any{"operation": "answer", "id": m.Ask.ID, "seen": "stale"}
			if m.Ask.Kind == "question" {
				answer["answers"] = map[string][]string{m.Ask.Questions[0].ID: {"Amber"}}
			} else {
				if !strings.Contains(m.Ask.Prompt, "cat shopping.txt") || m.Ask.Reason != "Needs the list" {
					t.Fatalf("wrong request: %+v", m.Ask)
				}
				answer["decision"] = decision
			}
			mine := slices.DeleteFunc(slices.Clone(m.Answers), func(s answerStatus) bool { return s.ID != m.Ask.ID })
			answer["attempt"] = fmt.Sprintf("%d-%d", len(answered), len(mine))
			if len(mine) == 0 { // An answer to other content is refused.
				if err := json.NewEncoder(c).Encode(answer); err != nil {
					t.Fatal(err)
				}
				continue
			}
			if mine[0].State != "stale" {
				continue
			}
			answered[m.Ask.ID] = true
			answer["seen"] = m.Ask.Seen
			if err := json.NewEncoder(c).Encode(answer); err != nil {
				t.Fatal(err)
			}
		}
		c.Close()
		if want := "Command: " + decision + ".\n\nColor: Amber."; m.Text != want || len(answered) != 2 {
			t.Fatalf("run %d: got %q after %d answers", i, m.Text, len(answered))
		}
		if len(m.Steps) == 0 || m.Ask != nil {
			t.Fatalf("steps %v ask %+v", m.Steps, m.Ask)
		}
		if m.ThreadID != thread {
			t.Fatal("another thread")
		}
	}
	checkAccess(t, d, thread, "approval-required", "untrusted/readOnly", "untrusted/readOnly")

	// A chat from the list opens at its newest question, with the earlier ones above it.
	c := dial()
	defer c.Close()
	c.SetDeadline(time.Now().Add(time.Minute))
	if _, err := c.Write(cardLine(t, cardRequest{Attach: true, History: true, EnvironmentID: "local", ThreadID: thread})); err != nil {
		t.Fatal(err)
	}
	var opened struct {
		snapshot
		Turns []replyTurn
	}
	if err := json.NewDecoder(c).Decode(&opened); err != nil {
		t.Fatal(err)
	}
	if opened.State != "complete" || opened.Text != "Command: decline.\n\nColor: Amber." || len(opened.Turns) != 1 ||
		opened.Turns[0].Question != "StudioAsk417" || opened.Turns[0].Text != "Command: accept.\n\nColor: Amber." || len(opened.Turns[0].Steps) != 2 {
		t.Fatalf("%+v", opened)
	}

	picture := filepath.Join(d.work, "shown.jpg")
	if err := os.WriteFile(picture, testPicture(t), 0o600); err != nil {
		t.Fatal(err)
	}
	var shown struct{ Picture []byte }
	for _, name := range []string{"shown.jpg", picture} {
		if err := json.Unmarshal(d.quickPicture(context.Background(), thread, name), &shown); err != nil || !bytes.Equal(shown.Picture, testPicture(t)) {
			t.Fatalf("picture %s: %d bytes, %v", name, len(shown.Picture), err)
		}
	}
	if got := string(d.quickPicture(context.Background(), thread, "/etc/passwd")); got != string(failure(errThread)) {
		t.Fatal("read a file that is not a picture")
	}
}

func TestCardSharedFile(t *testing.T) {
	r := testCard()
	valid := replyFile{"notes.txt", "text/plain", []byte("What time on Friday?")}
	r.Context = &replyContext{File: &valid}
	if _, ok := parseReply(cardLine(t, r)); !ok {
		t.Fatal("text attachment refused")
	}
	for _, f := range []replyFile{
		{"../notes.txt", "text/plain", valid.Data},
		{"notes\u202Etxt", "text/plain", valid.Data},
		{"file.pdf", "application/pdf", valid.Data},
		{"test.png", "image/png", testPicture(t)},
		{"test.jpg", "image/jpeg", valid.Data},
		{"notes", "text/plain", []byte{0, 1}},
		{"huge", "text/plain", bytes.Repeat([]byte("x"), (256<<10)+1)},
	} {
		r.Context.File = &f
		if _, ok := parseReply(cardLine(t, r)); ok {
			t.Errorf("invalid %q accepted", f.Name)
		}
	}
	r.Context = &replyContext{Picture: testPicture(t), File: &valid}
	if _, ok := parseReply(cardLine(t, r)); ok {
		t.Fatal("multiple files accepted")
	}
}

func TestOversizeLinkedPromptIsRefused(t *testing.T) {
	r := testCard()
	r.EnvironmentID = "studio"
	r.Text = strings.Repeat("Ж", 8000)
	if _, ok := parseReply(cardLine(t, r)); !ok {
		t.Fatal("valid boundary")
	}
	r.Text += "a"
	d := &daemon{}
	s := newService(anyone, d.call)
	s.stream = d.streamReply
	c := listen(t, s)()
	if _, err := c.Write(cardLine(t, r)); err != nil {
		t.Fatal(err)
	}
	var result obj
	if err := json.NewDecoder(c).Decode(&result); err != nil || result["state"] != "failed" || result["accepted"] != false {
		t.Fatal("missing definitive refusal", err)
	}
}

func TestLinkedTimelinePrompt(t *testing.T) {
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: "@timeline-" + secret()[:16], Net: "unix"})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	client, err := net.DialUnix("unix", nil, listener.Addr().(*net.UnixAddr))
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	server, err := listener.AcceptUnix()
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	client.SetReadDeadline(time.Now().Add(5 * time.Second))
	w := replyWriter{conn: server, request: &cardRequest{MessageID: "remote"}, target: &replyTarget{peer: true}, clientPrompt: "client"}
	stream := json.NewDecoder(client)
	for _, prompt := range []string{"prior", "remote"} {
		if err := w.emit(map[string]any{"promptId": prompt}); err != nil {
			t.Fatal(err)
		}
		var out map[string]any
		if err := stream.Decode(&out); err != nil {
			t.Fatal(err)
		}
		if prompt == "remote" {
			if out["promptId"] != "client" {
				t.Fatal("lost the correlation between the client and the displayed question")
			}
		} else if out["promptId"] != prompt {
			t.Fatal("matched an unrelated question")
		}
	}
}
