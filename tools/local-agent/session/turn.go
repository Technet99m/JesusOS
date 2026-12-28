package main

import (
	"context"
	"encoding/json"
	"slices"
	"time"
)

type turnError struct{ CodexErrorInfo json.RawMessage }

type notification struct {
	ThreadID, TurnID, ItemID, Delta string
	Item                            struct{ ID, Type, Text, Server, Tool string }
	Turn                            struct {
		ID, Status string
		Error      *turnError
	}
	Error *turnError
}

// classify maps Codex's error categories. Its messages are never read.
func (e *turnError) classify() code {
	if e == nil {
		return failed
	}
	var name string
	if json.Unmarshal(e.CodexErrorInfo, &name) == nil {
		if name == "unauthorized" {
			return signedOut
		}
		return failed
	}
	var info map[string]struct{ HTTPStatusCode *int }
	if json.Unmarshal(e.CodexErrorInfo, &info) != nil {
		return failed
	}
	for _, name := range []string{"httpConnectionFailed", "responseStreamConnectionFailed",
		"responseStreamDisconnected", "responseTooManyFailedAttempts"} {
		if detail, ok := info[name]; ok {
			switch {
			case detail.HTTPStatusCode == nil:
				return offline
			case *detail.HTTPStatusCode == 401:
				return signedOut
			}
		}
	}
	return failed
}

// allowed says whether an item may appear in a turn. Configuration already
// removes the other tools, so anything else means that a restriction failed.
func (n *notification) allowed() bool {
	switch n.Item.Type {
	case "userMessage", "agentMessage", "reasoning", "plan", "contextCompaction":
		return true
	case "mcpToolCall":
		return n.Item.Server == "phone" && slices.Contains(phoneTools, n.Item.Tool)
	}
	return false
}

// turn runs one real model turn. Every way out leaves no turn running: Codex
// confirmed its end, or the process was killed.
func (c *codex) turn(ctx context.Context, thread, text string, say func(string) error) error {
	events := c.subscribe()
	defer c.unsubscribe(events)
	limit := time.NewTimer(turnLimit)
	defer limit.Stop()

	var (
		turnID    string
		cause     code // Why this side is ending the turn.
		asked     bool
		grace     <-chan time.Time
		cancelled = ctx.Done()
		last      string // The answer item streamed last.
		size      int
		lost      time.Time // When the connection began to fail.
	)
	interrupt := func() {
		if cause != "" && turnID != "" && !asked {
			asked = true
			c.request("turn/interrupt", map[string]any{"threadId": thread, "turnId": turnID})
		}
	}
	halt := func(why code) {
		if cause == "" {
			cause, grace = why, time.After(stopGrace)
			interrupt()
		}
	}
	emit := func(item, text string) {
		if cause != "" || text == "" {
			return
		}
		if last != "" && last != item {
			text = "\n\n" + text
		}
		last = item
		if size += len(text); size > maxReply {
			halt(failed)
		} else if say(text) != nil {
			halt(stopped)
		}
	}

	_, reply := c.request("turn/start", map[string]any{
		"threadId": thread,
		"input":    []any{map[string]any{"type": "text", "text": text}},
	})
	for {
		select {
		case m := <-reply:
			reply = nil
			var r struct{ Turn struct{ ID string } }
			if decode(m, &r) != nil || r.Turn.ID == "" {
				if cause != "" {
					return cause
				}
				return failed
			}
			turnID = r.Turn.ID
			interrupt()
		case <-cancelled:
			cancelled = nil
			halt(stopped)
		case <-limit.C:
			halt(failed)
		case <-grace:
			c.kill()
			<-c.gone
			return cause
		case <-c.dead:
			if cause != "" {
				return cause
			}
			return failed
		case m := <-events.events:
			switch m.Method {
			case "error", "turn/started", "turn/completed", "item/started", "item/completed", "item/agentMessage/delta":
			default:
				continue
			}
			var n notification
			if json.Unmarshal(m.Params, &n) != nil {
				halt(failed)
				continue
			}
			if n.ThreadID != thread {
				continue
			}
			if m.Method == "turn/started" {
				if turnID == "" {
					turnID = n.Turn.ID
					interrupt()
				}
				continue
			}
			if turnID == "" || n.TurnID != turnID && n.Turn.ID != turnID {
				continue
			}
			if m.Method != "error" {
				lost = time.Time{}
			}
			switch m.Method {
			case "error": // Codex retries for half a minute, which is too long here.
				if n.Error.classify() != offline {
					lost = time.Time{}
				} else if lost.IsZero() {
					lost = time.Now()
				} else if time.Since(lost) > retryLimit {
					halt(offline)
				}
			case "item/agentMessage/delta":
				emit(n.ItemID, n.Delta)
			case "item/started", "item/completed":
				if !n.allowed() {
					halt(toolError)
				} else if n.Item.Type == "agentMessage" && m.Method == "item/completed" && last != n.Item.ID {
					emit(n.Item.ID, n.Item.Text) // It was not streamed.
				}
			case "turn/completed":
				switch {
				case cause != "":
					return cause
				case n.Turn.Status == "completed":
					return nil
				case n.Turn.Status == "interrupted":
					return stopped
				}
				return n.Turn.Error.classify()
			}
		}
	}
}
