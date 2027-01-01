package main

import (
	"encoding/json"
	"fmt"
	"reflect"
	"strings"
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
	if out["phoneTasks"] != nil {
		t.Fatal("only phone_start names a task")
	}
	plan := itemRow("plan", "R", "todo_list", "running", 10, obj{"steps": []any{
		obj{"id": "1", "text": "Open Calendar", "status": "completed"}, obj{"id": "2", "text": "Message Anna", "status": "pending"}}})
	if got := steps(t, mustApply(t, p, event(9, "turn-item.updated", plan))); got != "plan:Open Calendar:done|plan:Message Anna:pending" {
		t.Fatal(got)
	}
}

// The digest is the same as in TaskTextTest of PhoneAgent.
func TestReplyNamesItsPhoneTasks(t *testing.T) {
	const digest = "334d016f755cd6dc58c53a86e183882f8ec14f52fb05345887c8a5edd42c87b7"
	p := started(t)
	call := func(seq int, id, run, tool string, input any) obj {
		return event(seq, "turn-item.updated", itemRow(id, run, "dynamic_tool", "running", seq, obj{"toolName": tool, "input": input}))
	}
	out := mustApply(t, p,
		call(4, "a", "R", "phone.phone_start", obj{"task": " Hello!\r\n"}),
		call(5, "b", "R", "phone.phone_start", "odd"),
		call(6, "c", "R", "phone.phone_act", obj{"task": "other tool"}),
		call(7, "d", "R0", "phone.phone_start", obj{"task": "other run"}))
	if !reflect.DeepEqual(out["phoneTasks"], []string{digest}) {
		t.Fatalf("%v", out["phoneTasks"])
	}
	if raw, _ := json.Marshal(out); strings.Contains(string(raw), "Hello") {
		t.Fatalf("the task itself was reported: %s", raw)
	}
	for i := range 2 * phoneTaskLimit {
		out = mustApply(t, p, call(8+i, fmt.Sprint(i), "R", "phone.phone_start", obj{"task": fmt.Sprint(i)}))
	}
	tasks := out["phoneTasks"].([]string)
	if len(tasks) != phoneTaskLimit || tasks[phoneTaskLimit-1] != phoneTaskDigest("phone_start", json.RawMessage(fmt.Sprintf(`{"task":"%d"}`, 2*phoneTaskLimit-1))) {
		t.Fatalf("%v", tasks)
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
	good := cardAnswer{ID: "q", Seen: ask.Seen, Decision: "accept"}
	first, again := good.command(ask, "T"), good.command(ask, "T")
	if first == nil || first["decision"] != "accept" || first["requestId"] != "q" || first["threadId"] != "T" || !reflect.DeepEqual(first, again) {
		t.Fatalf("%v %v", first, again)
	}
	decline := cardAnswer{ID: "q", Seen: ask.Seen, Decision: "decline", Feedback: "Say 14:00"}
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
		return cardAnswer{ID: "q", Seen: ask.Seen, Answers: map[string][]string{"day": day, "who": who}}.command(ask, "T")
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
		`{"operation":"answer","id":"q","seen":"s","decision":"accept"}`:                       true,
		`{"operation":"answer","id":"q","seen":"s","answers":{"a":["b"]}}`:                     true,
		`{"operation":"answer","id":"q","seen":"s"}`:                                           false,
		`{"operation":"answer","id":"q","decision":"accept"}`:                                  false,
		`{"operation":"answer","id":"q","seen":"s","decision":"accept","answers":{"a":["b"]}}`: false,
		`{"operation":"answer","id":"q","seen":"s","decision":"accept","scope":"project"}`:     false,
		`{"operation":"cancel","id":"q","seen":"s","decision":"accept"}`:                       false,
		`{"operation":"answer","id":"q","seen":"s","decision":"accept"} {}`:                    false,
	} {
		if _, got := parseAnswer([]byte(line)); got != ok {
			t.Errorf("%s: %v", line, got)
		}
	}
}

func TestLinkedMachineKeepsItsApprovals(t *testing.T) {
	p, ask := asked(t, "approval_request", obj{"prompt": "x"}, nil)
	w := &replyWriter{request: &cardRequest{ThreadID: "T"}, target: &replyTarget{peer: true}}
	w.answer(t.Context(), p, cardAnswer{ID: "q", Seen: ask.Seen, Decision: "accept"})
	out := current(p)
	w.decorate(out)
	if out["answerable"] != false || out["answer"] != (answerStatus{"q", "stale"}) {
		t.Fatalf("%v", out)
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
	line := `{"operation":"answer","id":"q","seen":"s","decision":"accept"}` + "\n"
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
	w := &replyWriter{dispatched: make(chan dispatchedAnswer, queuedAnswers)}
	w.answered = answerStatus{"q", "sending"}
	if w.resumed(p) || w.answered.State != "sending" {
		t.Fatal("gave up on an answer that is still on its way")
	}
	// T3 took it while the subscription was down.
	w.dispatched <- dispatchedAnswer{"q", true}
	if !w.resumed(p) || w.answered != (answerStatus{"q", "failed"}) || w.resumed(p) {
		t.Fatalf("%+v", w.answered)
	}
	w.answered = answerStatus{"q", "sending"}
	if w.settle(dispatchedAnswer{"older", false}) || w.settle(dispatchedAnswer{"q", true}) || !w.settle(dispatchedAnswer{"q", false}) {
		t.Fatal("wrong result")
	}
	// Once T3 has closed the request, there is nothing to repeat.
	w.answered, w.accepted = answerStatus{"q", "sending"}, true
	mustApply(t, p, event(6, "runtime-request.updated", obj{"id": "q", "status": "resolved"}))
	if w.resumed(p) || ask == nil {
		t.Fatal("offered a closed request again")
	}
}
