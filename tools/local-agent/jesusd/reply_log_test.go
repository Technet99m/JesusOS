package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"reflect"
	"slices"
	"strings"
	"syscall"
	"testing"
	"time"
)

func steps(t *testing.T, out map[string]any) string {
	t.Helper()
	list, _ := out["steps"].([]replyStep)
	var text []string
	for _, s := range list {
		text = append(text, s.Kind+":"+s.Text+":"+s.State)
	}
	return strings.Join(text, "|")
}

func TestReplySteps(t *testing.T) {
	p := started(t)
	out := mustApply(t, p,
		event(4, "turn-item.updated", itemRow("b", "R", "file_change", "running", 5, obj{"title": nil, "fileName": "a\u202E\nb.txt", "diffStr": "PRIVATE"})),
		event(5, "turn-item.updated", itemRow("a", "R", "command_execution", "completed", 3, obj{"input": "ls -l", "output": "PRIVATE"})),
		event(6, "turn-item.updated", itemRow("c", "R", "dynamic_tool", "failed", 7, obj{"toolName": "phone_act", "input": obj{"text": "PRIVATE"}, "output": []any{"PRIVATE"}})),
		event(7, "turn-item.updated", itemRow("old", "R0", "web_search", "completed", 8, obj{"patterns": []any{"other turn"}})),
		// A later T3 may change a field. The step is left out, and the reply goes on.
		event(8, "turn-item.updated", itemRow("odd", "R", "web_search", "completed", 9, obj{"patterns": 7})))
	if got := steps(t, out); got != "command:ls -l:done|file:a b.txt:running|tool:phone_act:failed" {
		t.Fatal(got)
	}
	if raw, _ := json.Marshal(out); strings.Contains(string(raw), "PRIVATE") {
		t.Fatalf("tool data was reported: %s", raw)
	}
	if out["phoneCalls"] != nil {
		t.Fatal("the phone asks nothing for these")
	}
	plan := itemRow("plan", "R", "todo_list", "running", 10, obj{"steps": []any{
		obj{"id": "1", "text": "Open Calendar", "status": "completed"}, obj{"id": "2", "text": "Message Anna", "status": "pending"}}})
	if got := steps(t, mustApply(t, p, event(9, "turn-item.updated", plan))); got != "plan:Open Calendar:done|plan:Message Anna:pending" {
		t.Fatal(got)
	}
}

// Codex's IDs in T3's record of a tool call, as T3 0.1.18 writes them.
func phoneStart(id, run, turn, native string, position int) obj {
	return itemRow(id, run, "dynamic_tool", "running", position, obj{"toolName": "phone.phone_start", "input": obj{"task": "Hello!"},
		"providerTurnId": "provider-turn:provider:codex:native-turn:" + turn, "nativeItemRef": obj{"driver": "codex", "nativeId": native, "strength": "strong"}})
}

// The identity is the same as in interactive_test.go of phone-agent.
func TestReplyNamesItsPhoneCalls(t *testing.T) {
	const turn, other = "01a2a46a-145e-7833-8817-bc04ebc369f0", "01a2a46b-0000-7833-8817-bc04ebc369f0"
	const first = "ae8541bd17a76f5b86766adc98afa0b642a65cb37b9efb673c2b1afccd6a90b0"
	p := started(t)
	put := func(seq int, row obj, change obj) obj {
		for k, v := range change {
			row[k] = v
		}
		return event(seq, "turn-item.updated", row)
	}
	out := mustApply(t, p,
		put(4, phoneStart("a", "R", turn, "call_1", 4), nil),
		put(5, phoneStart("b", "R", turn, "call_x", 5), obj{"toolName": "phone.phone_act"}),
		// T3 has to say which call it is. A wrong shape costs only that, not the step.
		put(6, phoneStart("c", "R", "odd", "call_x", 6), nil),
		put(7, phoneStart("d", "R", turn, "call_x", 7), obj{"nativeItemRef": nil}),
		put(8, phoneStart("e", "R", turn, "call_x", 8), obj{"nativeItemRef": "odd", "providerTurnId": 7}),
		put(9, phoneStart("f", "R", turn, "call_x", 9), obj{"nativeItemRef": obj{"driver": "other", "nativeId": "call_x"}}),
		put(10, phoneStart("g", "R0", other, "call_1", 10), nil))
	if !reflect.DeepEqual(out["phoneCalls"], []string{first}) || len(out["steps"].([]replyStep)) != 6 {
		t.Fatalf("%v %v", out["phoneCalls"], out["steps"])
	}
	if raw, _ := json.Marshal(out); strings.Contains(string(raw), "Hello") || strings.Contains(string(raw), "call_1") {
		t.Fatalf("the call itself was reported: %s", raw)
	}
	for i := range 2 * phoneCallLimit {
		out = mustApply(t, p, put(11+i, phoneStart(fmt.Sprint(i), "R", turn, fmt.Sprint("later", i), 11+i), nil))
	}
	calls := out["phoneCalls"].([]string)
	if len(calls) != phoneCallLimit || slices.Contains(calls, first) {
		t.Fatalf("%v", calls)
	}
}

// Two chats may ask for the same task, and a refused attempt stays in the record of its run.
func TestSameTaskInAnotherChatIsAnotherCall(t *testing.T) {
	calls := func(turn, native string) []string {
		p := started(t)
		out := mustApply(t, p, event(4, "turn-item.updated", phoneStart("a", "R", turn, native, 4)))
		return out["phoneCalls"].([]string)
	}
	refused := calls("01a2a46b-0000-7833-8817-bc04ebc369f0", "call_1")
	if running := calls("01a2a46a-145e-7833-8817-bc04ebc369f0", "call_1"); slices.Contains(refused, running[0]) {
		t.Fatal("Stop would reach the chat whose attempt was refused")
	}
	if retry := calls("01a2a46a-145e-7833-8817-bc04ebc369f0", "call_2"); slices.Contains(calls("01a2a46a-145e-7833-8817-bc04ebc369f0", "call_1"), retry[0]) {
		t.Fatal("a second call looks like the first")
	}
}

// The phone asks for a device action right away, so the chat has to know the call while it runs.
func TestReplyNamesItsDeviceRequests(t *testing.T) {
	const turn = "01a2a46a-145e-7833-8817-bc04ebc369f0"
	p := started(t)
	var rows []any
	for i, tool := range []string{"device_actions", "device_run", "device_request"} {
		row := phoneStart(tool, "R", turn, "call_"+tool, 4+i)
		row["toolName"] = "device." + tool
		rows = append(rows, event(4+i, "turn-item.updated", row))
	}
	want := fmt.Sprintf("%x", sha256.Sum256([]byte(turn+"/call_device_request")))
	if out := mustApply(t, p, rows...); !reflect.DeepEqual(out["phoneCalls"], []string{want}) {
		t.Fatalf("%v", out["phoneCalls"])
	}
}

func TestReplyStepsAreBounded(t *testing.T) {
	p := started(t)
	var out map[string]any
	for i := range 2 * stepLimit {
		out = mustApply(t, p, event(4+i, "turn-item.updated", itemRow(fmt.Sprint(i), "R", "command_execution", "completed", 2+i, obj{"input": fmt.Sprint(i, strings.Repeat("é", 500))})))
	}
	list := out["steps"].([]replyStep)
	if len(list) != stepLimit || !strings.HasPrefix(list[stepLimit-1].Text, fmt.Sprint(2*stepLimit-1)) || len(list[0].Text) > stepTextLimit {
		t.Fatalf("%d steps, last %q", len(list), list[len(list)-1].Text)
	}
}

func asked(t *testing.T, kind string, extra, request obj) (*replyProjection, *replyAsk) {
	t.Helper()
	p := started(t)
	row := obj{"requestId": "q"}
	for k, v := range extra {
		row[k] = v
	}
	if request == nil {
		request = obj{"type": "live", "supportsFeedback": true}
	}
	out := mustApply(t, p, event(4, "runtime-request.updated", obj{"id": "q", "status": "pending", "responseCapability": request}),
		event(5, "turn-item.updated", itemRow("w", "R", kind, "waiting", 2, row)))
	if out["state"] != "waiting" {
		t.Fatalf("not waiting: %v", out)
	}
	ask, _ := out["ask"].(*replyAsk)
	return p, ask
}

func TestReplyAskShowsExactlyWhatIsApproved(t *testing.T) {
	_, ask := asked(t, "approval_request", obj{"requestKind": "command", "prompt": "rm a\u202Eb\r\nsecond\u200B", "reason": "why", "appName": "shell"}, nil)
	if ask == nil || ask.Kind != "command" || ask.Prompt != "rm a<U+202E>b\nsecond<U+200B>" || ask.Reason != "why" || ask.App != "shell" ||
		!reflect.DeepEqual(ask.Decisions, []string{"accept", "decline"}) || !ask.Feedback || ask.Truncated {
		t.Fatalf("%+v", ask)
	}
	// The wider choices that T3 offers stay in T3.
	_, ask = asked(t, "approval_request", obj{"requestKind": "permission", "prompt": "x", "options": []any{
		obj{"decision": "acceptAlways", "label": "Always"}, obj{"decision": "accept", "label": "Once", "warning": "careful"}, obj{"decision": "decline", "label": "No"}}},
		obj{"type": "live"})
	if !reflect.DeepEqual(ask.Decisions, []string{"accept", "decline"}) || ask.Warning != "careful" || ask.Feedback {
		t.Fatalf("%+v", ask)
	}
	_, ask = asked(t, "approval_request", obj{"requestKind": "command", "prompt": strings.Repeat("x", askTextLimit+1)}, nil)
	if !ask.Truncated || !reflect.DeepEqual(ask.Decisions, []string{"decline"}) {
		t.Fatalf("cut text can be accepted: %v", ask.Decisions)
	}
	for name, c := range map[string]struct {
		kind           string
		extra, request obj
	}{
		"no text":   {"approval_request", obj{"requestKind": "command"}, nil},
		"bad shape": {"approval_request", obj{"prompt": 7}, nil},
		"gone":      {"approval_request", obj{"prompt": "x"}, obj{"type": "not_resumable", "reason": "r"}},
		"secret":    {"secret_request", obj{"label": "PRIVATE", "prompt": "x"}, nil},
	} {
		if _, ask := asked(t, c.kind, c.extra, c.request); ask != nil {
			t.Errorf("%s: %+v", name, ask)
		}
	}
}

func TestReplyAskEnds(t *testing.T) {
	p, _ := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	out := mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
	if out["state"] != "working" || out["ask"] != nil || p.ask() != nil {
		t.Fatalf("%v", out)
	}
}

func TestAnswerMatchesWhatWasShown(t *testing.T) {
	p, ask := asked(t, "approval_request", obj{"requestKind": "command", "prompt": "one"}, nil)
	good := cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Decision: "accept"}
	first, again := good.command(ask, "T"), good.command(ask, "T")
	if first == nil || first["decision"] != "accept" || first["requestId"] != "q" || first["threadId"] != "T" || !reflect.DeepEqual(first, again) {
		t.Fatalf("%v %v", first, again)
	}
	decline := cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Decision: "decline", Feedback: "Say 14:00"}
	if c := decline.command(ask, "T"); c == nil || c["feedback"] != "Say 14:00" || c["commandId"] == first["commandId"] {
		t.Fatalf("%v", c)
	}
	for _, a := range []cardAnswer{
		{ID: "other", Seen: ask.Seen, Decision: "accept"},
		{ID: "q", Seen: "0", Decision: "accept"},
		{ID: "q", Seen: ask.Seen, Decision: "acceptAlways"},
		{ID: "q", Seen: ask.Seen, Decision: "accept", Feedback: "x"},
		{ID: "q", Seen: ask.Seen, Answers: map[string][]string{"q": {"x"}}},
	} {
		if a.command(ask, "T") != nil {
			t.Errorf("accepted %+v", a)
		}
	}
	// The same request with another text needs another tap.
	mustApply(t, p, event(6, "turn-item.updated", itemRow("w", "R", "approval_request", "waiting", 2, obj{"requestId": "q", "requestKind": "command", "prompt": "two"})))
	if good.command(p.ask(), "T") != nil {
		t.Fatal("answered a changed request")
	}
}

func TestAnswerQuestions(t *testing.T) {
	_, ask := asked(t, "user_input_request", obj{"questions": []any{
		obj{"id": "day", "header": "Day", "question": "Which?", "allowCustomAnswer": false, "options": []any{obj{"label": "Fri", "description": "d", "value": "friday"}, obj{"label": "Sat", "description": "d"}}},
		obj{"id": "who", "header": "Who", "question": "Who?", "multiSelect": true, "options": []any{}}}}, nil)
	if ask == nil || len(ask.Questions) != 2 {
		t.Fatalf("%+v", ask)
	}
	send := func(day, who []string) map[string]any {
		return cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Answers: map[string][]string{"day": day, "who": who}}.command(ask, "T")
	}
	if c := send([]string{"friday"}, []string{"Anna", "Maya"}); c == nil || !reflect.DeepEqual(c["answers"], map[string]any{"day": "friday", "who": []string{"Anna", "Maya"}}) {
		t.Fatalf("%v", c)
	}
	for _, day := range [][]string{nil, {"Fri"}, {"friday", "Sat"}} {
		if send(day, []string{"Anna"}) != nil {
			t.Errorf("accepted %v", day)
		}
	}
}

func TestParseAnswer(t *testing.T) {
	for line, ok := range map[string]bool{
		`{"operation":"answer","attempt":"1","id":"q","seen":"s","decision":"accept"}`:                       true,
		`{"operation":"answer","attempt":"1","id":"q","seen":"s","answers":{"a":["b"]}}`:                     true,
		`{"operation":"answer","id":"q","seen":"s","decision":"accept"}`:                                     false,
		`{"operation":"answer","attempt":"1","id":"q","seen":"s"}`:                                           false,
		`{"operation":"answer","attempt":"1","id":"q","decision":"accept"}`:                                  false,
		`{"operation":"answer","attempt":"1","id":"q","seen":"s","decision":"accept","answers":{"a":["b"]}}`: false,
		`{"operation":"answer","attempt":"1","id":"q","seen":"s","decision":"accept","scope":"project"}`:     false,
		`{"operation":"cancel","attempt":"1","id":"q","seen":"s","decision":"accept"}`:                       false,
		`{"operation":"answer","attempt":"1","id":"q","seen":"s","decision":"accept"} {}`:                    false,
	} {
		if _, got := parseAnswer([]byte(line)); got != ok {
			t.Errorf("%s: %v", line, got)
		}
	}
}

func TestLinkedMachineKeepsItsApprovals(t *testing.T) {
	p, ask := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	w := &replyWriter{request: &cardRequest{ThreadID: "T"}, target: &replyTarget{peer: true}}
	w.answer(t.Context(), p, cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Decision: "accept"})
	out := current(p)
	w.decorate(out)
	if out["answerable"] != false || !outcomes(out, answerStatus{"1", "q", "stale"}) {
		t.Fatalf("%v", out)
	}
}

// The request was settled elsewhere while the user was still writing. The card has to hear that nobody got the text.
func TestLateAnswerIsReportedWithoutARequest(t *testing.T) {
	p, ask := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
	w := &replyWriter{request: &cardRequest{ThreadID: "T"}, target: &replyTarget{}}
	w.answer(t.Context(), p, cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Decision: "decline", Feedback: "Say 14:00"})
	out := current(p)
	w.decorate(out)
	if out["ask"] != nil || !outcomes(out, answerStatus{"1", "q", "stale"}) {
		t.Fatalf("%v", out)
	}
}

func outcomes(out map[string]any, want ...answerStatus) bool {
	got, _ := out["answers"].([]answerStatus)
	return slices.Equal(got, want)
}

// T3 refuses the answer only after the request has closed, and after another one was answered. The card still has to
// hear it, for exactly that answer.
func TestLateRefusalIsReportedWithoutARequest(t *testing.T) {
	p, _ := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	w := &replyWriter{request: &cardRequest{ThreadID: "T"}, target: &replyTarget{}}
	w.answered.list = []answerStatus{{"1", "q", "sending"}}
	mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
	out := current(p)
	if w.decorate(out); out["ask"] != nil || !outcomes(out, answerStatus{"1", "q", "sending"}) {
		t.Fatalf("no verdict yet: %v", out)
	}
	w.answered.add(cardAnswer{Attempt: "2", ID: "r"}, "sending")
	w.answered.settle("2", "taken")
	w.answered.settle("1", "failed")
	if w.decorate(out); !outcomes(out, answerStatus{"1", "q", "failed"}, answerStatus{"2", "r", "taken"}) {
		t.Fatalf("%v", out)
	}
	// The first verdict is the last.
	if w.answered.settle("2", "failed"); w.answered.all()[1].State != "taken" {
		t.Fatal("changed a verdict")
	}
}

// An answer can't be lost behind many others while it is still on its way.
func TestOldOutcomesMakeRoom(t *testing.T) {
	var l answerLog
	l.add(cardAnswer{Attempt: "slow", ID: "q"}, "sending")
	for i := range 2 * keptAnswers {
		l.add(cardAnswer{Attempt: fmt.Sprint(i), ID: "r"}, "stale")
	}
	if all := l.all(); len(all) != keptAnswers || all[0].Attempt != "slow" || all[keptAnswers-1].Attempt != fmt.Sprint(2*keptAnswers-1) {
		t.Fatalf("%+v", all)
	}
}

func TestReplyHistoryComesOnceWithTheSnapshot(t *testing.T) {
	p := newReplyProjection("T", "M3")
	p.full, p.history = true, true
	note := "first" + appNote + `"Mail"`
	snapshot := snap(3, false, []any{runRow("R1", "M1", "completed"), runRow("R2", "M2", "completed"), runRow("R3", "M3", "running")},
		[]any{messageRow("M1", "R1", "user", note), messageRow("M2", "R2", "user", "second"), messageRow("M3", "R3", "user", "third")},
		[]any{promptRow("M1", "R1", 1), itemRow("s", "R1", "command_execution", "completed", 2, obj{"input": "ls"}), answerRow("A1", "R1", "one", 3, false),
			promptRow("M2", "R2", 4), answerRow("A2", "R2", "two", 5, false), promptRow("M3", "R3", 6), answerRow("A3", "R3", "thr", 7, true)})
	out := mustApply(t, p, snapshot)
	if out["text"] != "thr" || len(p.turns) != 2 || p.turns[0].Question != "first" || p.turns[0].Text != "one" || len(p.turns[0].Steps) != 1 ||
		p.turns[1].Question != "second" || p.turns[1].Text != "two" || p.question != "third" || p.history {
		t.Fatalf("%v %+v", out, p.turns)
	}
}

// Nobody takes an answer while T3 reconnects. Stop and a closed card must still get through.
func TestWaitingAnswerBlocksNeitherStopNorDetach(t *testing.T) {
	line := `{"operation":"answer","attempt":"1","id":"q","seen":"s","decision":"accept"}` + "\n"
	for name, c := range map[string]struct {
		then   string
		stops  bool
		queued int
	}{
		"stop":   {"{\"operation\":\"cancel\"}\n", true, 1},
		"detach": {"", false, 1},
		"flood":  {strings.Repeat(line, 2*queuedAnswers), false, queuedAnswers},
	} {
		answers, stop, done := make(chan cardAnswer, queuedAnswers), make(chan struct{}), make(chan struct{})
		go func() {
			defer close(done)
			readCard(strings.NewReader(line+c.then), answers, stop)
		}()
		select {
		case <-done:
		case <-time.After(5 * time.Second):
			t.Fatal(name, "was not noticed")
		}
		if closed(stop) != c.stops || len(answers) != c.queued {
			t.Errorf("%s: stopped %v, %d waiting", name, closed(stop), len(answers))
		}
	}
}

// An answer is sent once. Only when T3 reports the same open request again may the card repeat it.
func TestAnswerAfterReconnect(t *testing.T) {
	p, ask := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	w := &replyWriter{request: &cardRequest{ThreadID: "T"}, target: &replyTarget{}}
	w.answered.list = []answerStatus{{"1", "q", "sending"}}
	if w.resumed(p) {
		t.Fatal("gave up on an answer that is still on its way")
	}
	// Another tap on the same request isn't sent in the meantime, and the card hears that.
	w.answer(t.Context(), p, cardAnswer{Attempt: "2", ID: "q", Seen: ask.Seen, Decision: "accept"})
	w.answer(t.Context(), p, cardAnswer{Attempt: "1", ID: "q", Seen: ask.Seen, Decision: "accept"})
	if !slices.Equal(w.answered.all(), []answerStatus{{"1", "q", "sending"}, {"2", "q", "stale"}}) {
		t.Fatalf("%+v", w.answered.all())
	}
	// T3 took it while the subscription was down.
	w.answered.settle("1", "taken")
	if !w.resumed(p) || w.answered.all()[0].State != "failed" || w.resumed(p) {
		t.Fatalf("%+v", w.answered.all())
	}
	// Once T3 has closed the request, there is nothing to repeat.
	w.answered.list = []answerStatus{{"1", "q", "taken"}}
	mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
	if w.resumed(p) || w.answered.all()[0].State != "taken" {
		t.Fatal("offered a closed request again")
	}
}

// After a reconnect T3 sends what was missed one event at a time. Until it has caught up, a request that looks
// open may be answered already, so neither the card nor its waiting tap may rely on it.
func TestAnswerWaitsForTheWholeReplay(t *testing.T) {
	for name, still := range map[string]bool{"answered": false, "lost": true} {
		t.Run(name, func(t *testing.T) {
			p, _ := asked(t, "approval_request", obj{"prompt": "x"}, nil)
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				conn, rw := peerStopSocket(t, w, r)
				if conn == nil {
					return
				}
				defer conn.Close()
				send := func(values ...any) {
					peerStopWrite(conn, obj{"_tag": "Chunk", "requestId": "1", "values": values})
				}
				send(event(6, "turn-item.updated", itemRow("s", "R", "command_execution", "completed", 3, obj{"input": "ls"})))
				time.Sleep(300 * time.Millisecond) // Longer than the card waits between two updates.
				if still {
					send(obj{"kind": "synchronized"})
				} else {
					send(event(7, "runtime-request.updated", obj{"id": "q", "status": "resolved"}), obj{"kind": "synchronized"})
				}
				io.Copy(io.Discard, rw)
			}))
			defer server.Close()
			pair, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
			if err != nil {
				t.Fatal(err)
			}
			card := os.NewFile(uintptr(pair[1]), "card")
			defer card.Close()
			file := os.NewFile(uintptr(pair[0]), "daemon")
			conn, err := net.FileConn(file)
			file.Close()
			if err != nil {
				t.Fatal(err)
			}
			defer conn.Close()
			ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
			defer cancel()
			w := &replyWriter{conn: conn.(*net.UnixConn), request: &cardRequest{ThreadID: "T", MessageID: "U"},
				target:  &replyTarget{api: &replyAPI{client: server.Client(), origin: server.URL, token: "owner"}},
				answers: make(chan cardAnswer, queuedAnswers), last: map[string]any{"reason": "offline"}}
			w.answered.list = []answerStatus{{"1", "q", "taken"}}
			go func() {
				var stopping bool
				var attempts int
				w.subscribe(ctx, p, make(chan struct{}), &stopping, &attempts)
			}()
			line, err := bufio.NewReader(card).ReadString('\n')
			if err != nil {
				t.Fatal(err)
			}
			if failed := strings.Contains(line, `"state":"failed"`); failed != still || strings.Contains(line, `"ask"`) != still || !strings.Contains(line, `"ls"`) {
				t.Fatalf("the first report after the reconnect: %s", line)
			}
		})
	}
}
