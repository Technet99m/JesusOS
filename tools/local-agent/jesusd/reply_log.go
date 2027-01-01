package main

import (
	"bytes"
	"cmp"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	stepLimit     = 40
	stepTextLimit = 160
	askTextLimit  = 6 << 10
	askNoteLimit  = 1 << 10
	questionLimit = 4
	optionLimit   = 8
	answerLimit   = 12 << 10
	// Phone Use runs one task at a time, so only the newest can matter.
	phoneCallLimit = 8
)

// replyDetail is what the card shows of T3's work besides the answer. Tool output never gets here.
type replyDetail struct {
	Title       string
	Input       string
	Description string
	FileName    string
	Pattern     string
	Patterns    []string
	ToolName    string
	phoneCall   string // identity of a call that the phone can ask the user about
	Steps       []struct{ ID, Text, Status string }
	RequestKind string
	Prompt      string
	Reason      string
	AppName     string
	Options     []struct{ Decision, Label, Warning string }
	Questions   []struct {
		ID, Header, Question string
		Options              []struct{ Label, Description, Value string }
		MultiSelect          bool
		AllowCustomAnswer    *bool
	}
}

// detailFields names the fields each item type may fill. Anything else is never read, except for the IDs
// of a phone_start or device_request call, of which only a digest is kept. Only the shape of a listed field can be
// wrong, and then the detail is left out.
var detailFields = map[string][]string{
	"command_execution":  {"title", "input", "description"},
	"file_change":        {"title", "fileName"},
	"file_search":        {"title", "pattern"},
	"web_search":         {"title", "patterns"},
	"dynamic_tool":       {"title", "toolName"},
	"subagent":           {"title"},
	"todo_list":          {"steps"},
	"approval_request":   {"requestKind", "prompt", "reason", "appName", "options"},
	"user_input_request": {"questions"},
}

func (i *replyItem) UnmarshalJSON(raw []byte) error {
	type plain replyItem
	if err := json.Unmarshal(raw, (*plain)(i)); err != nil {
		return err
	}
	i.detail = nil
	names := detailFields[i.Type]
	if names == nil {
		return nil
	}
	var all, picked map[string]json.RawMessage
	if json.Unmarshal(raw, &all) != nil {
		return nil
	}
	picked = map[string]json.RawMessage{}
	for _, name := range names {
		if value, ok := all[name]; ok {
			picked[name] = value
		}
	}
	small, err := json.Marshal(picked)
	var d replyDetail
	if err == nil && json.Unmarshal(small, &d) == nil {
		if i.Type == "dynamic_tool" {
			d.phoneCall = phoneCallID(d.ToolName, all["providerTurnId"], all["nativeItemRef"])
		}
		i.detail = &d
	}
	return nil
}

var codexTurnID = regexp.MustCompile(`^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$`)

// phoneCallID identifies one phone_start or device_request call by Codex's IDs for its turn and item. Phone Use gets
// the same identity with the call itself, so that Stop and questions there reach this run and no other, even if another
// run asks for the same thing. See callOf in tools/phone-agent. It is "" when T3 does not say which call this is.
func phoneCallID(tool string, providerTurn, nativeItem json.RawMessage) string {
	var turn string
	var item struct{ Driver, NativeID string }
	asks := strings.HasSuffix(tool, "phone_start") || strings.HasSuffix(tool, "device_request")
	if !asks || json.Unmarshal(providerTurn, &turn) != nil ||
		json.Unmarshal(nativeItem, &item) != nil || item.Driver != "codex" || item.NativeID == "" {
		return ""
	}
	_, turn, _ = strings.Cut(turn, ":native-turn:")
	if !codexTurnID.MatchString(turn) {
		return ""
	}
	return fmt.Sprintf("%x", sha256.Sum256([]byte(turn+"/"+item.NativeID)))
}

type replyStep struct {
	ID    string `json:"id"`
	Kind  string `json:"kind"`
	Text  string `json:"text"`
	State string `json:"state"`
}

type stepRecord struct {
	runID     string
	position  int64
	plan      bool
	phoneCall string
	steps     []replyStep
}

func stepState(status string) string {
	switch status {
	case "completed":
		return "done"
	case "failed", "cancelled", "interrupted":
		return "failed"
	case "running", "waiting":
		return "running"
	}
	return "pending"
}

func (p *replyProjection) putSteps(i *replyItem) {
	d := i.detail
	if d == nil {
		return
	}
	r := &stepRecord{runID: i.RunID, position: i.Ordinal}
	add := func(id, kind, status string, text ...string) {
		for _, t := range text {
			if line := oneLine(t, stepTextLimit); line != "" {
				r.steps = append(r.steps, replyStep{id, kind, line, stepState(status)})
				return
			}
		}
	}
	switch i.Type {
	case "command_execution":
		add(i.ID, "command", i.Status, d.Description, d.Title, d.Input)
	case "file_change":
		add(i.ID, "file", i.Status, d.FileName, d.Title)
	case "file_search":
		add(i.ID, "search", i.Status, d.Title, d.Pattern)
	case "web_search":
		add(i.ID, "web", i.Status, append(slices.Clone(d.Patterns), d.Title)...)
	case "dynamic_tool":
		add(i.ID, "tool", i.Status, d.Title, d.ToolName)
		r.phoneCall = d.phoneCall
	case "subagent":
		add(i.ID, "agent", i.Status, d.Title)
	case "todo_list":
		r.plan = true
		for _, s := range d.Steps {
			add(s.ID, "plan", s.Status, s.Text)
		}
	default:
		return
	}
	if len(r.steps) == 0 {
		delete(p.steps, i.ID)
		return
	}
	p.steps[i.ID] = r
}

// phoneCalls lists the newest calls of the watched run that the phone can ask the user about.
func (p *replyProjection) phoneCalls() []string {
	last := map[string]int64{}
	for _, r := range p.steps {
		if r.phoneCall != "" && r.runID == p.promptRun && r.position > p.anchor {
			last[r.phoneCall] = max(last[r.phoneCall], r.position)
		}
	}
	out := slices.SortedFunc(maps.Keys(last), func(a, b string) int {
		if last[a] != last[b] {
			return cmp.Compare(last[a], last[b])
		}
		return strings.Compare(a, b)
	})
	return out[max(0, len(out)-phoneCallLimit):]
}

// progress lists the agent's own plan if it has one, and otherwise the tools it used. When there are too
// many, the newest stay.
func (p *replyProjection) progress() []replyStep {
	var tools []*stepRecord
	var plan *stepRecord
	for _, r := range p.steps {
		if r.runID != p.promptRun || r.position <= p.anchor {
			continue
		}
		if !r.plan {
			tools = append(tools, r)
		} else if plan == nil || r.position > plan.position {
			plan = r
		}
	}
	var out []replyStep
	if plan != nil {
		out = slices.Clone(plan.steps)
	} else {
		slices.SortFunc(tools, func(a, b *stepRecord) int {
			if a.position != b.position {
				return int(min(1, max(-1, a.position-b.position)))
			}
			return strings.Compare(a.steps[0].ID, b.steps[0].ID)
		})
		for _, r := range tools {
			out = append(out, r.steps...)
		}
	}
	return out[max(0, len(out)-stepLimit):]
}

// replyAsk is one open request exactly as the card shows it. Seen covers all of it, so an answer counts
// only for what the user actually read.
type replyAsk struct {
	ID        string          `json:"id"`
	Kind      string          `json:"kind"`
	Prompt    string          `json:"prompt,omitempty"`
	Reason    string          `json:"reason,omitempty"`
	App       string          `json:"app,omitempty"`
	Decisions []string        `json:"decisions,omitempty"`
	Warning   string          `json:"warning,omitempty"`
	Feedback  bool            `json:"feedback,omitempty"`
	Questions []replyQuestion `json:"questions,omitempty"`
	// The card can't show all of it, so it can't be agreed to there either.
	Truncated bool   `json:"truncated,omitempty"`
	Seen      string `json:"seen"`
}

type replyQuestion struct {
	ID       string        `json:"id"`
	Header   string        `json:"header,omitempty"`
	Question string        `json:"question"`
	Options  []replyChoice `json:"options,omitempty"`
	Many     bool          `json:"many,omitempty"`
	Custom   bool          `json:"custom,omitempty"`
}

type replyChoice struct {
	Label string `json:"label"`
	Note  string `json:"note,omitempty"`
	Value string `json:"value"`
}

// ask returns the request that blocks this turn, or nil if T3 alone can show or answer it.
func (p *replyProjection) ask() *replyAsk {
	var id string
	var open *replyWait
	for item, w := range p.waits {
		if !p.waiting(w) {
			continue
		}
		better := open == nil || (w.kind == "approval") != (open.kind == "approval") && w.kind == "approval"
		if open != nil && w.kind == open.kind {
			better = w.position < open.position || w.position == open.position && item < id
		}
		if better {
			id, open = item, &w
		}
	}
	if open == nil || open.requestID == "" || open.detail == nil {
		return nil
	}
	request, known := p.requests[open.requestID]
	if known && request.ResponseCapability.Type == "not_resumable" {
		return nil
	}
	d, a := open.detail, &replyAsk{ID: open.requestID}
	show := func(text string, limit int) string {
		out, cut := plain(text, limit)
		a.Truncated = a.Truncated || cut
		return out
	}
	if open.kind == "approval" {
		if strings.TrimSpace(d.Prompt) == "" && strings.TrimSpace(d.Reason) == "" {
			return nil
		}
		a.Kind = oneLine(d.RequestKind, 32)
		a.Prompt, a.Reason, a.App = show(d.Prompt, askTextLimit), show(d.Reason, askNoteLimit), show(d.AppName, 128)
		offered := map[string]bool{"accept": len(d.Options) == 0, "decline": len(d.Options) == 0}
		for _, o := range d.Options {
			// Agreeing for a whole session or for good is only possible in T3.
			offered[o.Decision] = true
			if o.Decision == "accept" {
				a.Warning = show(o.Warning, askNoteLimit)
			}
		}
		for _, decision := range []string{"accept", "decline", "cancel"} {
			if offered[decision] && !(decision == "accept" && a.Truncated) {
				a.Decisions = append(a.Decisions, decision)
			}
		}
		a.Feedback = known && request.ResponseCapability.SupportsFeedback && offered["decline"]
	} else {
		if len(d.Questions) == 0 || len(d.Questions) > questionLimit {
			return nil
		}
		a.Kind = "question"
		for _, q := range d.Questions {
			if q.ID == "" || strings.TrimSpace(q.Question) == "" || len(q.Options) > optionLimit {
				return nil
			}
			out := replyQuestion{ID: q.ID, Header: show(q.Header, 128), Question: show(q.Question, askNoteLimit), Many: q.MultiSelect,
				Custom: q.AllowCustomAnswer == nil || *q.AllowCustomAnswer}
			for _, o := range q.Options {
				value := o.Value
				if value == "" {
					value = o.Label
				}
				out.Options = append(out.Options, replyChoice{show(o.Label, 256), show(o.Description, 512), value})
			}
			a.Questions = append(a.Questions, out)
		}
		if a.Truncated {
			return nil
		}
	}
	raw, _ := json.Marshal(a)
	a.Seen = fmt.Sprintf("%x", sha256.Sum256(raw))[:32]
	return a
}

// plain keeps line breaks and makes every other control or invisible character visible, because text that
// someone agrees to must not be able to hide or reorder anything.
func plain(text string, limit int) (string, bool) {
	var b strings.Builder
	for _, r := range strings.ReplaceAll(strings.TrimSpace(text), "\r\n", "\n") {
		piece := string(r)
		switch {
		case r == '\n':
		case r == '\t':
			piece = "    "
		case unicode.In(r, unicode.Cc, unicode.Cf, unicode.Zl, unicode.Zp, unicode.Co, unicode.Variation_Selector):
			piece = fmt.Sprintf("<U+%04X>", r)
		}
		if b.Len()+len(piece) > limit {
			return b.String(), true
		}
		b.WriteString(piece)
	}
	return b.String(), false
}

// oneLine is for short labels, which nobody agrees to. They are cut with an ellipsis.
func oneLine(text string, limit int) string {
	if len(text) > 8*limit {
		text = text[:8*limit]
	}
	text = strings.Join(strings.FieldsFunc(text, func(r rune) bool {
		return unicode.IsSpace(r) || r == utf8.RuneError || unicode.In(r, unicode.Cc, unicode.Cf)
	}), " ")
	if len(text) <= limit {
		return text
	}
	end := limit - len("…")
	for !utf8.RuneStart(text[end]) {
		end--
	}
	return strings.TrimSpace(text[:end]) + "…"
}

// cardAnswer is one tap on the card. It names what the user saw.
type cardAnswer struct {
	// Attempt names this one submission, so that its outcome can't be taken for that of another tap.
	Attempt  string              `json:"attempt,omitempty"`
	ID       string              `json:"id"`
	Seen     string              `json:"seen"`
	Decision string              `json:"decision"`
	Feedback string              `json:"feedback"`
	Answers  map[string][]string `json:"answers"`
}

func parseAnswer(line []byte) (cardAnswer, bool) {
	var m struct {
		Operation string
		cardAnswer
	}
	dec := json.NewDecoder(bytes.NewReader(line))
	dec.DisallowUnknownFields()
	if len(line) > answerLimit || dec.Decode(&m) != nil || m.Operation != "answer" {
		return cardAnswer{}, false
	}
	if _, err := dec.Token(); err != io.EOF {
		return cardAnswer{}, false
	}
	a := m.cardAnswer
	return a, a.Attempt != "" && len(a.Attempt) <= 64 && a.ID != "" && a.Seen != "" && (a.Decision != "") != (len(a.Answers) > 0)
}

// command turns an answer into T3's command, or returns nil if it doesn't fit what the card showed.
func (a cardAnswer) command(ask *replyAsk, thread string) map[string]any {
	if ask == nil || a.ID != ask.ID || a.Seen != ask.Seen {
		return nil
	}
	// Repeating the same tap repeats the same command, which T3 runs once.
	same := a
	same.Attempt = ""
	content, _ := json.Marshal(same)
	out := map[string]any{"type": "runtime-request.respond", "commandId": relatedID(string(content), "answer"),
		"threadId": thread, "requestId": a.ID, "createdBy": "user", "creationSource": "mobile"}
	if ask.Kind != "question" {
		if !slices.Contains(ask.Decisions, a.Decision) {
			return nil
		}
		out["decision"] = a.Decision
		if a.Feedback != "" {
			if a.Decision != "decline" || !ask.Feedback {
				return nil
			}
			out["feedback"] = a.Feedback
		}
		return out
	}
	if a.Feedback != "" || a.Decision != "" || len(a.Answers) != len(ask.Questions) {
		return nil
	}
	answers := map[string]any{}
	for _, q := range ask.Questions {
		given := a.Answers[q.ID]
		if len(given) == 0 || len(given) > 1 && !q.Many {
			return nil
		}
		for _, value := range given {
			listed := slices.ContainsFunc(q.Options, func(o replyChoice) bool { return o.Value == value })
			if strings.TrimSpace(value) == "" || !listed && !q.Custom {
				return nil
			}
		}
		if q.Many {
			answers[q.ID] = given
		} else {
			answers[q.ID] = given[0]
		}
	}
	out["answers"] = answers
	return out
}

type answerStatus struct {
	Attempt string `json:"attempt"`
	ID      string `json:"id"` // of the request
	// "sending" until T3 says more, "taken" once it has the answer, "stale" if it wasn't what the card showed or
	// came too late, and "failed" if T3 did not confirm it. Only the last may be repeated.
	State string `json:"state"`
}

// Every snapshot carries all of them, so that the card may miss any snapshot but the last.
const keptAnswers = 16

// answerLog has the outcome of each answer on this connection, oldest first. Dispatches report to it on their own.
type answerLog struct {
	mu      sync.Mutex
	list    []answerStatus
	changed chan struct{} // holds one
}

func (l *answerLog) add(a cardAnswer, state string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.list) >= keptAnswers {
		// One that is still on its way is needed longer.
		if i := slices.IndexFunc(l.list, func(s answerStatus) bool { return s.State != "sending" }); i >= 0 {
			l.list = slices.Delete(l.list, i, i+1)
		}
	}
	l.list = append(l.list, answerStatus{a.Attempt, a.ID, state})
}

// settle notes the end of one dispatch, whatever was answered since.
func (l *answerLog) settle(attempt, state string) {
	l.mu.Lock()
	for i := range l.list {
		if l.list[i].Attempt == attempt && l.list[i].State == "sending" {
			l.list[i].State = state
		}
	}
	l.mu.Unlock()
	select {
	case l.changed <- struct{}{}:
	default:
	}
}

func (l *answerLog) all() []answerStatus {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.Clone(l.list)
}

func (l *answerLog) sending(match func(answerStatus) bool) bool {
	return slices.ContainsFunc(l.all(), func(s answerStatus) bool { return s.State == "sending" && match(s) })
}

// answer sends one answer, and never a second one to the same request while the first may still arrive.
func (w *replyWriter) answer(ctx context.Context, p *replyProjection, a cardAnswer) {
	if slices.ContainsFunc(w.answered.all(), func(s answerStatus) bool { return s.Attempt == a.Attempt }) {
		return
	}
	command := a.command(p.ask(), w.request.ThreadID)
	if command == nil || w.target.peer || w.answered.sending(func(s answerStatus) bool { return s.ID == a.ID }) {
		w.answered.add(a, "stale")
		return
	}
	w.answered.add(a, "sending")
	w.sending.Add(1)
	go func() {
		defer w.sending.Done()
		// Closing the card right after the tap must not take the answer back.
		if w.target.api.dispatch(context.WithoutCancel(ctx), command) == nil {
			w.answered.settle(a.Attempt, "taken")
		} else {
			w.answered.settle(a.Attempt, "failed")
		}
	}()
}

// resumed compares the answers T3 has taken with the first report of a new subscription. If the request is still
// open there, T3 has lost the answer, and waiting for it any longer would block the card for good. A dispatch
// that is still on its way is left alone. Repeating the same tap repeats the same command.
func (w *replyWriter) resumed(p *replyProjection) bool {
	ask := p.ask()
	if ask == nil {
		return false
	}
	w.answered.mu.Lock()
	defer w.answered.mu.Unlock()
	lost := false
	for i := range w.answered.list {
		if s := &w.answered.list[i]; s.ID == ask.ID && s.State == "taken" {
			s.State, lost = "failed", true
		}
	}
	return lost
}

// A dispatch over loopback that takes longer than this has failed.
const lastAnswers = 5 * time.Second

// finish gives every answer an outcome before the last snapshot, as nothing can correct it after that.
func (w *replyWriter) finish() {
	// Nobody has looked at these, and there is nothing left to answer.
	for len(w.answers) > 0 {
		w.answered.add(<-w.answers, "stale")
	}
	limit := time.After(lastAnswers)
	for w.answered.sending(func(answerStatus) bool { return true }) {
		select {
		case <-w.answered.changed:
		case <-limit:
			for _, s := range w.answered.all() {
				w.answered.settle(s.Attempt, "failed")
			}
		}
	}
}

// flush passes on what was tapped just before the card was closed.
func (w *replyWriter) flush(ctx context.Context, p *replyProjection) {
	for len(w.answers) > 0 {
		w.answer(ctx, p, <-w.answers)
	}
}

// decorate adds what belongs to this connection and not to the thread.
func (w *replyWriter) decorate(out map[string]any) {
	delete(out, "answers")
	// Also if the request has gone. The card still has to learn what became of the user's words.
	if all := w.answered.all(); len(all) > 0 {
		out["answers"] = all
	}
	if ask, _ := out["ask"].(*replyAsk); ask != nil {
		// A linked machine accepts approvals only in its own T3.
		out["answerable"] = !w.target.peer
	}
}

func current(p *replyProjection) map[string]any { return maps.Clone(p.last) }
