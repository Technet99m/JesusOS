package main

import (
	"bytes"
	"context"
	"encoding/json"
	"maps"
	"regexp"
	"slices"
	"time"

	"jesusos.org/t3bridge/ws"
)

var turnID = regexp.MustCompile(`^[a-zA-Z0-9_:%-]{1,768}$`)

// Resolve an attachment once against T3's own snapshot. Never move to the
// next run just because it appears in a later snapshot.
func bindPrompt(r *cardRequest, p *replyProjection, raw json.RawMessage) error {
	if !r.Attach && p.promptID != "" && r.TurnID == "" {
		return nil
	}
	var c replyChunk
	if json.Unmarshal(raw, &c) != nil {
		return disconnected
	}
	if c.Kind != "snapshot" {
		return nil
	}
	if c.Projection == nil || c.Projection.Thread.ID != r.ThreadID {
		return refused
	}
	// A promoted prompt is a user item in a run whose original
	// userMessageId belongs to another question. On reconnect require
	// explicit evidence in this thread, never just a new active run.
	if p.promptID != "" {
		previous := r.TurnID
		if r.originalTurn != "" {
			previous = r.originalTurn
		}
		run, err := promptDestination(c, p.promptID, previous)
		if err != nil || r.originalTurn != "" && run != r.TurnID {
			return refused
		}
		if run != "" {
			r.TurnID = run
			return nil
		}
	}
	if r.History && p.promptID == "" && r.TurnID == "" {
		// A chat picked from the list opens at its newest question.
		for _, m := range slices.Backward(c.Projection.Messages) {
			began := slices.ContainsFunc(c.Projection.Runs, func(run replyRun) bool { return run.Prompt == m.ID })
			if began && m.Role == "user" && m.ThreadID == r.ThreadID && m.RunID != "" {
				p.promptID, r.TurnID = m.ID, m.RunID
				return nil
			}
		}
		return refused
	}
	var selected replyRun
	for _, run := range c.Projection.Runs {
		if r.TurnID != "" && run.ID != r.TurnID || p.promptID != "" && run.Prompt != p.promptID {
			continue
		}
		if p.promptID == "" && r.TurnID == "" && run.Status != "running" && run.Status != "waiting" && run.Status != "preparing" {
			continue
		}
		if selected.ID != "" {
			return refused
		}
		selected = run
	}
	if selected.Prompt == "" {
		return refused
	}
	p.promptID = selected.Prompt
	r.TurnID = selected.ID
	return nil
}

func promptDestination(c replyChunk, prompt, previous string) (string, error) {
	s := c.Projection
	var destination string
	record := func(thread, id, run string) error {
		if thread == s.Thread.ID && id == prompt && run != "" {
			if destination != "" && destination != run {
				return refused
			}
			destination = run
		}
		return nil
	}
	for _, m := range s.Messages {
		if m.Role == "user" && record(m.ThreadID, m.ID, m.RunID) != nil {
			return "", refused
		}
	}
	item := func(i replyItem) error {
		if i.Type == "user_message" {
			return record(i.ThreadID, i.MessageID, i.RunID)
		}
		return nil
	}
	for _, i := range s.Items {
		if item(i) != nil {
			return "", refused
		}
	}
	for _, row := range s.Visible {
		if (row.Visibility == "local" || row.ThreadID == s.Thread.ID) && item(row.Item) != nil {
			return "", refused
		}
	}
	if destination == "" {
		return "", nil
	}
	found, moved := false, previous == "" || previous == destination
	for _, run := range s.Runs {
		if run.ID == destination {
			found = true
		}
		if run.ID == previous && run.Prompt == prompt && (run.Status == "cancelled" || run.Status == "queued") {
			moved = true
		}
	}
	if !found || !moved {
		return "", refused
	}
	return destination, nil
}

func (w *replyWriter) watch(ctx context.Context, stop <-chan struct{}) {
	r := w.request
	p := newReplyProjection(r.ThreadID, r.MessageID)
	if r.Attach || w.target.peer && r.TurnID != "" {
		p.full = true
	}
	p.history = r.History
	var stopping bool
	var attempts int
	for ctx.Err() == nil {
		err := w.subscribe(ctx, p, stop, &stopping, &attempts)
		if err == nil || ctx.Err() != nil {
			if w.fresh && !stopping && !closed(stop) {
				w.flush(ctx, p)
			}
			return
		}
		if err == refused || err == unauthorized {
			reason := "other"
			if stopping {
				// The original message may already be running. A refused
				// interrupt is neither a dropped stream nor an unsent request.
				reason = "stop_refused"
			}
			w.emit(map[string]any{"state": "failed", "reason": reason})
			return
		}
		if err == renewPeer {
			continue
		}
		attempts++
		if attempts > 12 {
			w.emit(map[string]any{"state": "failed", "reason": "offline"})
			return
		}
		status := maps.Clone(w.last)
		if status == nil {
			status = map[string]any{"state": "working"}
		}
		status["reason"] = "offline"
		if w.emit(status) != nil {
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Second << min(attempts-1, 3)):
		}
	}
}

const renewPeer stage = "renew peer subscription"

func (w *replyWriter) subscribe(ctx context.Context, p *replyProjection, stop <-chan struct{}, stopping *bool, attempts *int) error {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	t, r := w.target, w.request
	s, err := t.api.open(ctx)
	if err != nil {
		return err
	}
	defer s.Close()
	p.synced = false
	tag, payload := "orchestration.subscribeThread", p.payload()
	var renew <-chan time.Time
	if t.peer {
		if !t.authorized(r.ThreadID) {
			return refused
		}
		stopRoute := context.AfterFunc(t.route.lifetime, cancel)
		defer stopRoute()
		// Peer reads only accept a fresh snapshot or a matching snapshot
		// hash. Do not reuse a local event-log cursor on another server.
		tag = "peerLinks.subscribeThread"
		payload = map[string]any{"environmentId": t.env, "threadId": r.ThreadID, "acceptTextDeltas": payload["acceptTextDeltas"]}
		// An open peer stream can outlive revocation by 30 seconds. Reopen
		// with fresh authorization instead of relying on the link list.

	}
	if writeRPC(s, tag, payload) != nil {
		return disconnected
	}
	incoming := make(chan []effectMessage)
	go receiveReply(ctx, s, incoming)
	tick := time.NewTicker(100 * time.Millisecond)
	defer tick.Stop()
	ping := time.NewTicker(10 * time.Second)
	defer ping.Stop()
	idle := time.NewTimer(30 * time.Second)
	defer idle.Stop()
	var pending map[string]any
	if *stopping {
		stop = nil
	}
	var interrupt <-chan error
	// Until this subscription has caught up, the request may already be answered.
	var answers <-chan cardAnswer
	w.fresh = false
	halted := stop
	var fileToken string
	var sent bool
	for {
		if *stopping && !sent && p.promptRun != "" {
			renew = nil
			sent = true
			result := make(chan error, 1)
			interrupt = result
			run := p.promptRun
			cmd := map[string]any{"type": "run.interrupt", "commandId": relatedID(run, "interrupt"), "threadId": r.ThreadID, "runId": run, "holdQueue": true}
			if p.runs[run].Status == "queued" {
				cmd["type"] = "queued-run.cancel"
				cmd["commandId"] = relatedID(run, "cancel-queued")
				delete(cmd, "holdQueue")
			}
			if t.fileThread {
				// The session may have expired or been paired again since this
				// stream opened. Without a current one, never use the link.
				api := t.files(r.ThreadID)
				if api == nil {
					return refused
				}
				fileToken = api.token
				go func() { result <- api.dispatch(ctx, cmd) }()
			} else if t.peer {
				queued := p.runs[run].Status == "queued"
				go func() {
					if queued {
						if err := t.bridge.cancelQueued(ctx, t.env, r.ThreadID, run); err != disconnected {
							result <- err
							return
						}
					}
					result <- t.bridge.interrupt(ctx, t.env, r.ThreadID, run, relatedID(run, "interrupt"))
				}()
			} else {
				go func() { result <- t.api.dispatch(ctx, cmd) }()
			}
		}
		select {
		case <-ctx.Done():
			if t.peer && t.route.lifetime.Err() != nil {
				return refused
			}
			return nil
		case <-renew:
			if pending != nil && w.emit(pending) != nil {
				return nil
			}
			return renewPeer
		case <-idle.C:
			return disconnected
		case <-ping.C:
			if s.Send([]byte(`{"_tag":"Ping"}`)) != nil {
				return disconnected
			}
		case <-stop:
			*stopping = true
			stop = nil
		case a := <-answers:
			// Stop came after it, and ends the request as well.
			if *stopping || closed(halted) {
				w.answered.add(a, "stale")
			} else {
				w.answer(ctx, p, a)
			}
			if pending == nil {
				pending = current(p)
			}
		case <-w.answered.changed:
			if pending == nil && p.last != nil {
				pending = current(p)
			}
		case err := <-interrupt:
			if err == unauthorized && t.fileThread {
				// Expire only the token this Stop used, not a newer one.
				return t.expireFiles(fileToken)
			}
			if err != nil && err != runEnded {
				if err == refused || err == unauthorized {
					return err
				}
				return disconnected
			}
			if t.peer {
				renew = time.After(5 * time.Second)
			}
		case <-tick.C:
			if pending != nil && p.synced {
				if w.emit(pending) != nil || terminalReply(pending) {
					return nil
				}
				pending = nil
			}
		case batch, ok := <-incoming:
			if !ok {
				return disconnected
			}
			idle.Reset(30 * time.Second)
			for _, m := range batch {
				if m.RequestID != "1" {
					continue
				}
				if m.Tag == "Exit" {
					if bytes.Contains(m.Exit.Cause, []byte(`"unreachable"`)) {
						return disconnected
					}
					return refused
				}
				if m.Tag != "Chunk" {
					continue
				}
				for _, raw := range m.Values {
					if r.Attach || t.peer && r.TurnID != "" {
						if err := bindPrompt(r, p, raw); err != nil {
							return err
						}
					}
					next, err := p.apply(raw)
					if err != nil {
						return err
					}
					// Count consecutive failures, not the number of reconnections
					// during an otherwise healthy long-running conversation.
					// A snapshot proves the subscription works, not that the
					// pending interrupt reached the remote machine.
					if !*stopping {
						*attempts = 0
					}
					if t.peer && renew == nil && !sent {
						renew = time.After(5 * time.Second)
					}
					if next != nil {
						pending = next
					}
					if p.turns != nil {
						w.turns, w.question, p.turns = p.turns, p.question, nil
					}
					if p.synced && p.last != nil && answers == nil {
						answers, w.fresh = w.answers, true
						if w.resumed(p) && pending == nil {
							pending = current(p)
						}
					}
					if p.synced && pending == nil && w.last["reason"] == "offline" && p.last != nil {
						pending = p.last
					}
				}
				if pending != nil && terminalReply(pending) {
					w.emit(pending)
					return nil
				}
				if s.Send([]byte(`{"_tag":"Ack","requestId":"1"}`)) != nil {
					return disconnected
				}
			}
		}
	}
}

func closed(c <-chan struct{}) bool {
	select {
	case <-c:
		return true
	default:
		return false
	}
}

func receiveReply(ctx context.Context, s *ws.Socket, out chan<- []effectMessage) {
	defer close(out)
	for {
		batch, err := readRPC(s)
		if err != nil {
			return
		}
		select {
		case out <- batch:
		case <-ctx.Done():
			return
		}
	}
}
