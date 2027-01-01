package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"strconv"
	"unicode/utf16"
	"unicode/utf8"
)

const (
	replyTextLimit = 64 << 10
	// T3 stops asking for text deltas after this many mismatches; full records always apply.
	replyDeltaRetries = 2
	// Settled replies kept while the prompt has not been seen yet.
	replyUnmatchedLimit = 256
)

// replyProjection reduces T3 0.1.18's orchestration.subscribeThread stream to the answer to one prompt.
// It is not safe for concurrent use.
//
// Several values can describe one change, such as a queued prompt that is cancelled as a turn and then
// joins the running one. They share a Chunk, so publish only the last non-nil result of each Chunk.
type replyProjection struct {
	threadID, promptID string

	resumable  bool // sequence is a position to resume from
	sequence   int64
	eventLogID string
	deltaFails int
	synced     bool // the current subscription has caught up, so an open request is really open
	// full asks for the whole thread instead of its recent window. The window leaves out old turns and
	// queued turns that were cancelled. Set it before the first payload to find a prompt that may be old.
	full bool

	matched    bool // the prompt has been seen
	deleted    bool
	promptRun  string // the run the prompt belongs to now; it changes when a queued prompt steers another
	promptSeen bool   // actual user message or item, not just a run header
	anchor     int64  // the prompt's timeline position, 0 if unknown
	runs       map[string]replyRun
	messages   map[string]*replyRecord // assistant messages by message ID
	items      map[string]*replyRecord // assistant turn items by turn item ID
	order      int64                   // arrival order of messages, which have no position of their own
	waits      map[string]replyWait    // open requests by turn item ID
	requests   map[string]replyRequest // by runtime request ID
	steps      map[string]*stepRecord  // tools and plans by turn item ID
	streaming  map[string]bool         // other turn items that can receive text deltas

	// history asks for the earlier questions once. They are in turns after the first full snapshot.
	history  bool
	turns    []replyTurn
	question string // the watched one

	last map[string]any
}

type replyRun struct {
	ID     string `json:"id"`
	Prompt string `json:"userMessageId"`
	Status string `json:"status"`
}

type replyRecord struct {
	messageID, runID string
	position         int64
	phase            string
	async, streaming bool
	text             replyText
}

type replyWait struct {
	runID, requestID, kind string
	position               int64
	detail                 *replyDetail
}

type replyMessage struct {
	ID        string          `json:"id"`
	ThreadID  string          `json:"threadId"`
	RunID     string          `json:"runId"`
	Role      string          `json:"role"`
	Text      json.RawMessage `json:"text"`
	Streaming bool            `json:"streaming"`
}

// replyItem names only what the projection uses, so tool output is never kept. See detailFields for the rest.
type replyItem struct {
	ID          string          `json:"id"`
	ThreadID    string          `json:"threadId"`
	RunID       string          `json:"runId"`
	Type        string          `json:"type"`
	Status      string          `json:"status"`
	Ordinal     int64           `json:"ordinal"`
	MessageID   string          `json:"messageId"`
	Phase       string          `json:"phase"`
	Delivery    string          `json:"delivery"`
	Text        json.RawMessage `json:"text"`
	TextOmitted bool            `json:"textOmitted"`
	Streaming   bool            `json:"streaming"`
	RequestID   string          `json:"requestId"`
	detail      *replyDetail
}

type replyRequest struct {
	ID                 string `json:"id"`
	Status             string `json:"status"`
	ResponseCapability struct {
		Type             string `json:"type"`
		SupportsFeedback bool   `json:"supportsFeedback"`
	} `json:"responseCapability"`
}

type replyChunk struct {
	Kind       string `json:"kind"`
	EventLogID string `json:"eventLogId"`
	Sequence   *int64 `json:"sequence"`

	SnapshotSequence *int64 `json:"snapshotSequence"`
	HasMoreHistory   bool   `json:"hasMoreHistory"`
	Projection       *struct {
		Thread struct {
			ID string `json:"id"`
		} `json:"thread"`
		Runs     []replyRun     `json:"runs"`
		Messages []replyMessage `json:"messages"`
		Items    []replyItem    `json:"turnItems"`
		Visible  []struct {
			Visibility string    `json:"visibility"`
			ThreadID   string    `json:"sourceThreadId"`
			Item       replyItem `json:"item"`
		} `json:"visibleTurnItems"`
		Requests []replyRequest `json:"runtimeRequests"`
	} `json:"projection"`

	Event *struct {
		Type     string          `json:"type"`
		ThreadID string          `json:"threadId"`
		Payload  json.RawMessage `json:"payload"`
	} `json:"event"`

	Target       string          `json:"target"`
	ID           string          `json:"id"`
	MirrorItemID string          `json:"mirrorItemId"`
	Offset       int             `json:"offset"`
	Text         json.RawMessage `json:"chunk"`
	Done         bool            `json:"done"`
}

func newReplyProjection(threadID, messageID string) *replyProjection {
	p := &replyProjection{threadID: threadID, promptID: messageID}
	p.reset()
	return p
}

func (p *replyProjection) reset() {
	p.promptRun, p.anchor, p.order = "", 0, 0
	p.promptSeen = false
	p.runs = map[string]replyRun{}
	p.messages = map[string]*replyRecord{}
	p.items = map[string]*replyRecord{}
	p.waits = map[string]replyWait{}
	p.requests = map[string]replyRequest{}
	p.steps = map[string]*stepRecord{}
	p.streaming = map[string]bool{}
}

// payload is the subscribeThread request for a first connection or for a resume after the last applied value.
func (p *replyProjection) payload() map[string]any {
	out := map[string]any{
		"threadId":                p.threadID,
		"requestCompletionMarker": true,
		"acceptTextDeltas":        p.deltaFails < replyDeltaRetries,
		"acceptCompactItemBodies": true,
	}
	if !p.full {
		out["acceptBoundedSnapshot"] = true
		out["acceptCompactTurnItems"] = true
		out["acceptPrunedOffWindowMessages"] = true
	}
	if p.resumable {
		out["afterSequence"] = p.sequence
		if p.eventLogID != "" {
			out["eventLogId"] = p.eventLogID
		}
	}
	return out
}

// apply takes one element of an Effect RPC Chunk's values. It returns the whole reply when it changed and
// nil otherwise. After an error, reconnect with a new payload, which asks for what is needed to recover.
func (p *replyProjection) apply(chunk json.RawMessage) (map[string]any, error) {
	var c replyChunk
	if err := json.Unmarshal(chunk, &c); err != nil {
		return nil, p.restart("unreadable T3 thread update")
	}
	switch c.Kind {
	case "synchronized":
		// T3 leaves the ID out when it is the one the request named.
		if c.EventLogID != "" {
			p.eventLogID = c.EventLogID
		}
		p.synced = true
		return nil, nil
	case "snapshot":
		return p.applySnapshot(&c)
	case "event", "text-delta":
		if c.Sequence == nil {
			return nil, p.restart("T3 thread update has no sequence")
		}
		if !p.resumable {
			return nil, p.restart("T3 thread update came before its snapshot")
		}
		if *c.Sequence <= p.sequence {
			return nil, nil
		}
		if c.Kind == "text-delta" {
			if err := p.applyDelta(&c); err != nil {
				// The position is unchanged, so the resume replays this text as a full record.
				p.deltaFails++
				return nil, err
			}
		} else if err := p.applyEvent(&c); err != nil {
			return nil, p.restart(err.Error())
		}
		p.sequence = *c.Sequence
		return p.changed(), nil
	}
	return nil, nil // a kind added by a later T3
}

// restart drops the position, so the next payload asks for a snapshot.
func (p *replyProjection) restart(why string) error {
	p.resumable = false
	return errors.New(why)
}

func (p *replyProjection) applySnapshot(c *replyChunk) (map[string]any, error) {
	s := c.Projection
	if s == nil || c.SnapshotSequence == nil {
		return nil, p.restart("incomplete T3 thread snapshot")
	}
	if s.Thread.ID != p.threadID {
		return nil, p.restart("T3 sent a different thread")
	}
	p.reset()
	p.deleted = false
	for _, r := range s.Runs {
		p.runs[r.ID] = r
		if r.Prompt == p.promptID {
			p.matched, p.promptRun = true, r.ID
		}
	}
	for _, r := range s.Requests {
		p.requests[r.ID] = r
	}
	for i := range s.Messages {
		if err := p.putMessage(&s.Messages[i]); err != nil {
			return nil, p.restart(err.Error())
		}
	}
	for i := range s.Items {
		if err := p.putItem(&s.Items[i]); err != nil {
			return nil, p.restart(err.Error())
		}
	}
	// A compact snapshot sends the thread's own items only here. Rows inherited from a fork are not ours.
	for i := range s.Visible {
		row := &s.Visible[i]
		if row.Visibility != "local" && row.ThreadID != p.threadID {
			continue
		}
		if err := p.putItem(&row.Item); err != nil {
			return nil, p.restart(err.Error())
		}
	}
	p.sequence, p.resumable, p.synced = *c.SnapshotSequence, true, true
	run, found := p.runs[p.promptRun]
	if p.matched && !p.full && (!found || (c.HasMoreHistory && run.Status == "completed" && p.reply(true) == nil)) {
		p.full = true
		return nil, p.restart("the turn is outside T3's recent history")
	}
	p.deleted = p.matched && !found
	if p.history && p.matched {
		p.history, p.turns = false, p.earlier(c)
	}
	p.prune()
	return p.changed(), nil
}

func (p *replyProjection) applyEvent(c *replyChunk) error {
	e := c.Event
	if e == nil {
		return errors.New("T3 thread event has no body")
	}
	if e.ThreadID != p.threadID {
		return nil
	}
	read := func(to any) error {
		if json.Unmarshal(e.Payload, to) != nil {
			return fmt.Errorf("unreadable T3 %s event", e.Type)
		}
		return nil
	}
	switch e.Type {
	case "thread.deleted":
		p.deleted = p.matched
	case "run.created", "run.updated":
		var r replyRun
		if err := read(&r); err != nil {
			return err
		}
		p.runs[r.ID] = r
		// Once the prompt's own message has named a run, only that message can move it.
		if r.Prompt == p.promptID && p.promptRun == "" {
			p.matched, p.promptRun = true, r.ID
		}
	case "runtime-request.updated":
		var r replyRequest
		if err := read(&r); err != nil {
			return err
		}
		p.requests[r.ID] = r
	case "message.updated":
		var m replyMessage
		if err := read(&m); err != nil {
			return err
		}
		if err := p.putMessage(&m); err != nil {
			return err
		}
	case "turn-item.updated":
		var i replyItem
		if err := read(&i); err != nil {
			return err
		}
		if err := p.putItem(&i); err != nil {
			return err
		}
	}
	p.prune()
	return nil
}

func (p *replyProjection) putMessage(m *replyMessage) error {
	if m.ThreadID != p.threadID {
		return nil
	}
	if m.Role == "user" && m.ID == p.promptID && m.RunID != "" {
		if m.RunID != p.promptRun {
			p.anchor = 0
		}
		p.matched, p.promptSeen, p.promptRun = true, true, m.RunID
	}
	if m.Role != "assistant" {
		return nil
	}
	text, err := newReplyText(m.Text)
	if err != nil {
		return err
	}
	position := p.order + 1
	if old := p.messages[m.ID]; old != nil {
		position = old.position
	} else {
		p.order = position
	}
	p.messages[m.ID] = &replyRecord{messageID: m.ID, runID: m.RunID, position: position, streaming: m.Streaming, text: text}
	return nil
}

func (p *replyProjection) putItem(i *replyItem) error {
	if i.ThreadID != p.threadID {
		return nil
	}
	delete(p.streaming, i.ID)
	switch i.Type {
	case "user_message":
		if i.MessageID == p.promptID && i.RunID != "" {
			p.matched, p.promptSeen, p.promptRun, p.anchor = true, true, i.RunID, i.Ordinal
		}
	case "assistant_message":
		r := &replyRecord{messageID: i.MessageID, runID: i.RunID, position: i.Ordinal, phase: i.Phase,
			async: i.Delivery == "async", streaming: i.Streaming}
		if i.TextOmitted {
			m := p.messages[i.MessageID]
			if m == nil {
				return errors.New("T3 left out a reply's text")
			}
			r.text = m.text.clone()
		} else {
			text, err := newReplyText(i.Text)
			if err != nil {
				return err
			}
			r.text = text
		}
		p.items[i.ID] = r
	case "approval_request":
		p.putWait(i, "approval")
	case "user_input_request", "secret_request", "link_request", "handoff_request", "feedback_request":
		p.putWait(i, "user_step")
	default:
		p.putSteps(i)
		if i.Streaming {
			p.streaming[i.ID] = true
		}
	}
	return nil
}

func (p *replyProjection) putWait(i *replyItem, kind string) {
	switch i.Status {
	case "pending", "running", "waiting":
		p.waits[i.ID] = replyWait{i.RunID, i.RequestID, kind, i.Ordinal, i.detail}
	default:
		delete(p.waits, i.ID)
	}
}

func (p *replyProjection) applyDelta(c *replyChunk) error {
	var records []*replyRecord
	switch c.Target {
	case "message":
		m := p.messages[c.ID]
		if m == nil {
			return errors.New("T3 text delta for an unknown message")
		}
		records = append(records, m)
		if c.MirrorItemID != "" {
			i := p.items[c.MirrorItemID]
			if i == nil {
				return errors.New("T3 text delta for an unknown item")
			}
			records = append(records, i)
		}
	case "turn-item":
		i := p.items[c.ID]
		if i == nil {
			if !p.streaming[c.ID] {
				return errors.New("T3 text delta for an unknown item")
			}
			if c.Done {
				delete(p.streaming, c.ID)
			}
			return nil
		}
		records = append(records, i)
	default: // plans are not replies
		return nil
	}
	add, err := newReplyText(c.Text)
	if err != nil {
		return err
	}
	// Check every record before changing any, so an error leaves the state as it was.
	for _, r := range records {
		if !r.streaming || r.text.length != c.Offset {
			return errors.New("T3 text delta does not continue the reply")
		}
	}
	for _, r := range records {
		r.text.append(add)
		r.streaming = !c.Done
	}
	p.prune()
	return nil
}

// prune forgets what can no longer be part of the answer, so a long subscription stays small.
func (p *replyProjection) prune() {
	if p.promptRun == "" {
		if len(p.messages)+len(p.items)+len(p.runs)+len(p.waits)+len(p.requests)+len(p.steps) <= replyUnmatchedLimit {
			return
		}
		p.requests = map[string]replyRequest{}
	}
	for id, r := range p.steps {
		if r.runID != p.promptRun {
			delete(p.steps, id)
		}
	}
	for _, records := range []map[string]*replyRecord{p.messages, p.items} {
		for id, r := range records {
			if r.runID != p.promptRun && !r.streaming {
				delete(records, id)
			}
		}
	}
	for id, w := range p.waits {
		if w.runID != p.promptRun {
			delete(p.waits, id)
		}
	}
	for id, r := range p.runs {
		if id == p.promptRun {
			continue
		}
		switch r.Status {
		case "completed", "interrupted", "failed", "cancelled", "rolled_back":
			delete(p.runs, id)
		}
	}
	for id, r := range p.requests {
		if r.Status != "pending" && !p.waitsFor(id) {
			delete(p.requests, id)
		}
	}
}

func (p *replyProjection) waitsFor(requestID string) bool {
	for _, w := range p.waits {
		if w.requestID == requestID {
			return true
		}
	}
	return false
}

// reply is the message that answers the prompt so far: the newest one with text after the prompt.
func (p *replyProjection) reply(ended bool) *replyRecord {
	pick := func(records map[string]*replyRecord, allow func(*replyRecord) bool) *replyRecord {
		var best *replyRecord
		for _, r := range records {
			if r.runID == p.promptRun && r.text.length > 0 && allow(r) && (best == nil || r.position > best.position) {
				best = r
			}
		}
		return best
	}
	after := func(r *replyRecord) bool { return r.position > p.anchor && !r.async }
	if ended {
		if r := pick(p.items, func(r *replyRecord) bool { return after(r) && r.phase != "commentary" }); r != nil {
			return r
		}
	}
	// A message is briefly, or in a long turn's window always, without its item.
	hasItem := map[string]bool{}
	for _, r := range p.items {
		hasItem[r.messageID] = true
	}
	loose := pick(p.messages, func(r *replyRecord) bool { return !hasItem[r.messageID] })
	if r := pick(p.items, after); r != nil {
		return r
	}
	if loose != nil || !ended {
		return loose
	}
	// The turn ended without a new message after a steer, so its last one is the answer.
	return pick(p.items, func(*replyRecord) bool { return true })
}

func (p *replyProjection) changed() map[string]any {
	if !p.matched {
		return nil
	}
	var out map[string]any
	if p.deleted {
		// Nothing more can arrive. Keep a finished answer as it was.
		if p.last == nil || p.last["state"] == "complete" || p.last["state"] == "interrupted" || p.last["state"] == "failed" {
			return nil
		}
		out = map[string]any{}
		for k, v := range p.last {
			out[k] = v
		}
		delete(out, "kind")
		delete(out, "ask")
		out["state"] = "interrupted"
	} else {
		run, ok := p.runs[p.promptRun]
		if !ok {
			return nil
		}
		out = map[string]any{"threadId": p.threadID, "turnId": run.ID}
		if p.promptSeen {
			out["promptId"] = p.promptID
		}
		state := "working"
		switch run.Status {
		case "queued":
			state = "queued"
		case "waiting":
			state = "waiting"
		case "completed":
			state = "complete"
		case "interrupted", "cancelled", "rolled_back":
			state = "interrupted"
		case "failed":
			state = "failed"
		}
		if state == "working" || state == "waiting" {
			if kind := p.waitKind(); kind != "" {
				state = "waiting"
				out["kind"] = kind
				if ask := p.ask(); ask != nil {
					out["ask"] = ask
				}
			}
		}
		out["state"] = state
		if calls := p.phoneCalls(); len(calls) > 0 {
			out["phoneCalls"] = calls
		}
		if steps := p.progress(); len(steps) > 0 {
			out["steps"] = steps
		}
		out["messageId"], out["text"], out["truncated"] = "", "", false
		if r := p.reply(state == "complete" || state == "interrupted" || state == "failed"); r != nil {
			out["messageId"] = r.messageID
			out["text"], out["truncated"] = r.text.markdown(r.streaming)
			if state == "complete" {
				out["finalMessageId"] = r.messageID
			}
		}
	}
	if reflect.DeepEqual(out, p.last) {
		return nil
	}
	p.last = out
	// The caller adds fields to its copy, which must not affect the comparison above.
	result := make(map[string]any, len(out)+2)
	for k, v := range out {
		result[k] = v
	}
	return result
}

// waiting reports whether a request of this turn still needs an answer.
func (p *replyProjection) waiting(w replyWait) bool {
	status := p.requests[w.requestID].Status
	return w.runID == p.promptRun && (w.requestID == "" || status == "" || status == "pending")
}

// waitKind reports an open request of this turn. An approval comes first, because it blocks a tool.
func (p *replyProjection) waitKind() string {
	kind := ""
	for _, w := range p.waits {
		if !p.waiting(w) {
			continue
		}
		if w.kind == "approval" {
			return w.kind
		}
		kind = w.kind
	}
	return kind
}

// replyText counts in UTF-16 units, as T3's delta offsets do. A delta can split a surrogate pair, so units
// are kept instead of a Go string. Only the part that can be shown is stored; length covers all of it.
type replyText struct {
	units  []uint16
	length int
}

func newReplyText(raw json.RawMessage) (replyText, error) {
	units, err := jsonUnits(raw)
	if err != nil {
		return replyText{}, err
	}
	var t replyText
	t.append(replyText{units, len(units)})
	return t, nil
}

func (t replyText) clone() replyText {
	return replyText{append([]uint16(nil), t.units...), t.length}
}

func (t *replyText) append(add replyText) {
	// Every unit is at least one byte of UTF-8, so this always holds enough. Stop at the first gap.
	if room := replyTextLimit + 1 - len(t.units); room > 0 && len(t.units) == t.length {
		t.units = append(t.units, add.units[:min(room, len(add.units))]...)
	}
	t.length += add.length
}

func (t *replyText) markdown(streaming bool) (string, bool) {
	units := t.units
	if n := len(units); streaming && n == t.length && n > 0 && units[n-1] >= 0xd800 && units[n-1] < 0xdc00 {
		units = units[:n-1] // the other half of this character is still to come
	}
	text := string(utf16.Decode(units))
	if len(text) <= replyTextLimit && len(t.units) == t.length {
		return text, false
	}
	end := min(replyTextLimit, len(text))
	for end > 0 && end < len(text) && !utf8.RuneStart(text[end]) {
		end--
	}
	return text[:end], true
}

// jsonUnits decodes a JSON string without replacing an unpaired surrogate, as encoding/json would.
func jsonUnits(raw json.RawMessage) ([]uint16, error) {
	bad := errors.New("T3 reply text is not a string")
	if len(raw) < 2 || raw[0] != '"' {
		return nil, bad
	}
	body := raw[1 : len(raw)-1]
	units := make([]uint16, 0, len(body))
	for len(body) > 0 {
		if body[0] != '\\' {
			r, size := utf8.DecodeRune(body)
			units = utf16.AppendRune(units, r)
			body = body[size:]
			continue
		}
		if len(body) < 2 {
			return nil, bad
		}
		if body[1] == 'u' {
			if len(body) < 6 {
				return nil, bad
			}
			n, err := strconv.ParseUint(string(body[2:6]), 16, 16)
			if err != nil {
				return nil, bad
			}
			units = append(units, uint16(n))
			body = body[6:]
			continue
		}
		c := body[1]
		switch c {
		case 'n':
			c = '\n'
		case 't':
			c = '\t'
		case 'r':
			c = '\r'
		case 'b':
			c = '\b'
		case 'f':
			c = '\f'
		}
		units = append(units, uint16(c))
		body = body[2:]
	}
	return units, nil
}
