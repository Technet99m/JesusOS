package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"image/jpeg"
	"io"
	"maps"
	"net"
	"regexp"
	"strings"
	"sync"
	"time"
	"unicode"
)

var routeID = regexp.MustCompile(`^[a-zA-Z0-9_-][a-zA-Z0-9_:-]{0,255}$`)

type replyContext struct {
	App     string
	Picture []byte
	File    *replyFile
}
type cardRequest struct {
	ModelSelection                                                       *cardModel `json:"modelSelection,omitempty"`
	QuickTitle                                                           string
	EnvironmentID, ThreadID, CommandID, MessageID, TurnID, Text, RouteID string
	Attach                                                               bool
	// The first snapshot then also has the earlier questions and answers.
	History bool
	Context *replyContext
	// Only the persisted peer mapping may supply this, never the wire request.
	originalTurn string
}

func parseReply(line []byte) (cardRequest, bool) {
	var envelope struct {
		Operation string
		Reply     cardRequest
	}
	dec := json.NewDecoder(bytes.NewReader(line))
	dec.DisallowUnknownFields()
	if dec.Decode(&envelope) != nil || envelope.Operation != "reply" {
		return cardRequest{}, false
	}
	if _, err := dec.Token(); err != io.EOF {
		return cardRequest{}, false
	}
	r := envelope.Reply
	if r.ModelSelection != nil && (r.Attach || r.ThreadID != "" || !r.ModelSelection.valid()) {
		return r, false
	}
	if len(r.RouteID) > 64 || !routeID.MatchString(r.EnvironmentID) || r.ThreadID != "" && !routeID.MatchString(r.ThreadID) {
		return r, false
	}
	if r.QuickTitle != "" && (r.Attach || r.ThreadID != "" || r.RouteID != "" || r.EnvironmentID != "local" || len(r.QuickTitle) > 512 || strings.TrimSpace(r.QuickTitle) == "" || strings.IndexFunc(r.QuickTitle, unicode.IsControl) >= 0) {
		return r, false
	}
	if r.History && !r.Attach {
		return r, false
	}
	if r.Attach {
		return r, r.ThreadID != "" && r.Text == "" && r.CommandID == "" && r.Context == nil && (r.TurnID == "" || turnID.MatchString(r.TurnID)) && (r.MessageID == "" || turnID.MatchString(r.MessageID))
	}
	if !taskID.MatchString(r.CommandID) || !taskID.MatchString(r.MessageID) || r.TurnID != "" || strings.TrimSpace(r.Text) == "" || len(r.Text) > 16000 {
		return r, false
	}
	if c := r.Context; c != nil {
		if len(c.App) > 256 || strings.IndexFunc(c.App, unicode.IsControl) >= 0 {
			return r, false
		}
		if c.File != nil && (c.Picture != nil || !c.File.valid()) {
			return r, false
		}
		if c.Picture != nil {
			cfg, err := jpeg.DecodeConfig(bytes.NewReader(c.Picture))
			if err != nil || len(c.Picture) > 300<<10 || cfg.Width > 1024 || cfg.Height > 1024 {
				return r, false
			}
		}
	}
	return r, true
}

// Every effect of one tap has a stable and distinct ID, including thread
// creation. A lost acknowledgement must never generate a second prompt.
func relatedID(command, kind string) string {
	b := sha256.Sum256([]byte("reply/" + kind + "/" + command))
	b[6] = b[6]&15 | 0x50
	b[8] = b[8]&63 | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

func (r cardRequest) prompt() string {
	if r.Context == nil || r.Context.App == "" {
		return r.Text
	}
	return r.Text + appNote + fmt.Sprintf("%q", r.Context.App)
}

func (r cardRequest) message(ctx context.Context, api *replyAPI) (map[string]any, error) {
	text := r.prompt()
	attachments := []map[string]any{}
	if c := r.Context; c != nil {
		if len(c.Picture) > 0 {
			image, err := api.upload(ctx, "image", "Context.jpg", "image/jpeg", c.Picture)
			if err != nil {
				return nil, err
			}
			attachments = append(attachments, image)
		} else if f := c.File; f != nil {
			kind := "file"
			if strings.HasPrefix(f.MimeType, "image/") {
				kind = "image"
			}
			item, err := api.upload(ctx, kind, f.Name, f.MimeType, f.Data)
			if err != nil {
				return nil, err
			}
			attachments = append(attachments, item)
		}
	}
	return map[string]any{"type": "message.dispatch", "commandId": r.CommandID, "threadId": r.ThreadID, "messageId": r.MessageID, "text": text, "attachments": attachments, "dispatchMode": map[string]string{"type": "start_immediately"}, "createdBy": "user", "creationSource": "mobile"}, nil
}

type replyTarget struct {
	api               *replyAPI
	env, label, title string
	peer              bool
	bridge            *peerMCP
	route             *peerRoute
	project           string
	daemon            *daemon
	fileThread        bool
	capped            bool // the link gives less than full access
}

// This client can only open a thread from the phone's own project. Resolve
// from T3's shell on each start, including when an externally supplied id
// happens to be well-formed. No server address comes from the card.
func (t *replyTarget) prepare(ctx context.Context, r *cardRequest, root string) error {
	var env struct{ EnvironmentID, Label, ServerVersion string }
	if err := t.api.get(ctx, "/.well-known/t3/environment", &env); err != nil {
		return err
	}
	if env.ServerVersion != "0.1.18" || !routeID.MatchString(env.EnvironmentID) {
		return refused
	}
	t.env, t.label = env.EnvironmentID, env.Label
	if r.EnvironmentID != "local" && r.EnvironmentID != t.env {
		t.peer, t.env, t.label = true, r.EnvironmentID, ""
		return nil
	}
	if r.RouteID != "" {
		return refused
	}
	var sh struct {
		Projects []struct {
			ID, WorkspaceRoot     string
			ArchivedAt            *string
			DefaultModelSelection json.RawMessage
		}
		Threads []struct {
			ID, ProjectID, Title  string
			DeletedAt, ArchivedAt *string
			Lineage               struct{ RelationshipToParent string }
		}
	}
	if err := t.api.get(ctx, "/api/orchestration/shell", &sh); err != nil {
		return err
	}
	for _, p := range sh.Projects {
		if p.WorkspaceRoot != root || p.ArchivedAt != nil || p.ID == "" {
			continue
		}
		if r.ThreadID != "" {
			for _, th := range sh.Threads {
				if th.ID == r.ThreadID && th.ProjectID == p.ID && th.DeletedAt == nil && th.ArchivedAt == nil && th.Lineage.RelationshipToParent != "subagent" {
					t.title = th.Title
					return nil
				}
			}
			return refused
		}
		if r.ModelSelection != nil && !t.api.models(ctx).supports(*r.ModelSelection) {
			return modelUnavailable
		}
		r.ThreadID = relatedID(r.CommandID, "thread")
		model := r.creationModel(p.DefaultModelSelection)
		title := "New thread"
		if r.QuickTitle != "" {
			title = r.QuickTitle
		}
		err := t.api.dispatch(ctx, map[string]any{"type": "thread.create", "commandId": relatedID(r.CommandID, "create"), "threadId": r.ThreadID, "projectId": p.ID, "title": title, "modelSelection": model, "runtimeMode": fullAccess, "interactionMode": "default", "branch": nil, "worktreePath": nil, "createdBy": "user", "creationSource": "mobile"})
		if err != nil || r.QuickTitle == "" {
			return err
		}
		// A replay of a card after promotion must not hide the thread again.
		for _, th := range sh.Threads {
			if th.ID == r.ThreadID {
				return nil
			}
		}
		// Failing to organize must not block a conversation or cause a second launch.
		_ = t.api.quickTag(ctx, r.ThreadID, relatedID(r.CommandID, "quick"), true)
		return nil
	}
	return refused
}

func terminalReply(m map[string]any) bool {
	switch m["state"] {
	case "failed", "complete", "interrupted":
		return true
	}
	return false
}

// One owner writes complete, monotonically numbered replacements. Keeping
// the most recent replacement avoids queuing every provider token on Android.
type replyWriter struct {
	conn         *net.UnixConn
	seq          int64
	target       *replyTarget
	request      *cardRequest
	last         map[string]any
	clientPrompt string // Android UUID, before the peer maps it to a T3 prompt

	answers    chan cardAnswer
	dispatched chan dispatchedAnswer
	answered   answerStatus
	accepted   bool // whether T3 has taken the answer
	fresh      bool // whether the current subscription has caught up
	sending    sync.WaitGroup
	turns      []replyTurn // not sent yet
	question   string      // the watched one, sent with them
}

func (w *replyWriter) emit(m map[string]any) error {
	w.seq++
	out := maps.Clone(m)
	// messageId identifies the answer. Only a projection matched to the
	// original user message can attest to a move between runs.
	if prompt, ok := out["promptId"].(string); ok && prompt == w.request.MessageID && w.clientPrompt != "" {
		out["promptId"] = w.clientPrompt
	}
	out["seq"], out["threadId"], out["environmentId"] = w.seq, w.request.ThreadID, w.target.env
	if w.target.label != "" {
		out["environment"] = w.target.label
	}
	if w.target.title != "" {
		out["title"] = w.target.title
	}
	for _, key := range []string{"turnId", "messageId", "text"} {
		if _, ok := out[key]; !ok {
			out[key] = ""
		}
	}
	if _, ok := out["truncated"]; !ok {
		out["truncated"] = false
	}
	if w.target.capped {
		out["capped"] = true
	}
	w.decorate(out)
	w.last = out
	if w.turns != nil {
		out = maps.Clone(out)
		out["turns"], out["question"], w.turns = w.turns, w.question, nil
	}
	w.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	return json.NewEncoder(w.conn).Encode(out)
}

// The card waits for the result of an answer before it sends another one.
const queuedAnswers = 4

// readCard takes commands until the card detaches, stops the run or sends something else. Answers wait in
// their queue while T3 reconnects, because Stop and a closed card must still be noticed then.
func readCard(conn io.Reader, answers chan<- cardAnswer, stop chan<- struct{}) {
	reader := bufio.NewReaderSize(conn, answerLimit)
	for {
		line, err := reader.ReadSlice('\n')
		if err != nil {
			return
		}
		if bytes.Equal(line, []byte("{\"operation\":\"cancel\"}\n")) {
			close(stop)
			_, _ = reader.ReadByte()
			return
		}
		a, ok := parseAnswer(line)
		if !ok {
			return
		}
		select {
		case answers <- a:
		default:
			return
		}
	}
}

func (d *daemon) streamReply(conn *net.UnixConn, line []byte) {
	r, ok := parseReply(line)
	if !ok {
		// A refused attachment cannot say whether a previous send succeeded.
		if r.Attach {
			send(conn, []byte(`{"seq":1,"state":"failed","reason":"other"}`+"\n"))
		} else {
			send(conn, []byte(`{"seq":1,"state":"failed","reason":"other","accepted":false}`+"\n"))
		}
		return
	}
	ctx, closeStream := context.WithTimeout(context.Background(), 25*time.Minute)
	defer closeStream()
	// EOF means detach. Only an explicit command from this same authenticated
	// connection can interrupt the run observed by this card, or answer its request.
	answers := make(chan cardAnswer, queuedAnswers)
	stop := make(chan struct{})
	go func() {
		defer closeStream()
		readCard(conn, answers, stop)
	}()
	t := &replyTarget{env: r.EnvironmentID, daemon: d}
	w := &replyWriter{conn: conn, target: t, request: &r, clientPrompt: r.MessageID,
		answers: answers, dispatched: make(chan dispatchedAnswer, queuedAnswers)}
	originalThread := r.ThreadID
	reject := func(err error) {
		event := map[string]any{"state": "failed", "reason": "other"}
		if err == modelUnavailable {
			event["reason"] = "model_unavailable"
		}
		// A failed observation says nothing about the original dispatch.
		if !r.Attach {
			// A fresh thread ID may have been allocated before creation was
			// refused. It isn't a destination for a corrected question.
			r.ThreadID = originalThread
			event["accepted"] = false
		}
		w.emit(event)
	}
	api, release, err := d.replyAPI(ctx, "orchestration:read", "orchestration:operate")
	if err != nil {
		reject(err)
		return
	}
	defer release()
	defer w.sending.Wait()
	t.api = api
	if err = t.prepare(ctx, &r, d.work); err != nil {
		reject(err)
		return
	}
	// Once submission starts, detaching the card must not abort recording
	// a successful command. An unlink still cancels the peer operation.
	submit, finish := context.WithTimeout(context.WithoutCancel(ctx), 100*time.Second)
	defer finish()
	if t.peer {
		err = t.remote(submit, &r)
	} else if !r.Attach {
		cmd, prepareErr := r.message(submit, api)
		if prepareErr != nil {
			reject(prepareErr)
			return
		}
		err = api.dispatch(submit, cmd)
	}
	if !r.Attach || err != nil {
		if err != nil {
			// Dispatch may already have committed. Only definitive refusals
			// allow the card to offer resubmission as a new request.
			if err == refused || err == modelUnavailable {
				reject(err)
			} else {
				w.emit(map[string]any{"state": "failed", "reason": "offline"})
			}
			return
		}
		if w.emit(map[string]any{"state": "queued", "accepted": true}) != nil {
			return
		}
	}
	w.watch(ctx, stop)
	if ctx.Err() == context.DeadlineExceeded && !terminalReply(w.last) {
		w.emit(map[string]any{"state": "failed", "reason": "limit"})
	}
}
