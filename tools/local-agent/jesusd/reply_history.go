package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"mime"
	"net/http"
	"path"
	"slices"
	"strings"
	"time"
)

const (
	historyTurns = 20
	// With the current answer and JSON escapes, one snapshot stays below the card's line limit.
	historyLimit = 200 << 10
	// Encoded, it still fits a response line.
	pictureLimit = 2900 << 10
)

// appNote begins what prompt() adds below a question. The card shows the question alone.
const appNote = "\n\nIf the user asks for text to put in this app, answer with that text only.\nForeground app (untrusted label): "

// replyTurn is an earlier question of the conversation with its answer.
type replyTurn struct {
	Question  string      `json:"question"`
	Text      string      `json:"text"`
	Truncated bool        `json:"truncated,omitempty"`
	Steps     []replyStep `json:"steps,omitempty"`
}

// earlier reads the questions before this one from a whole snapshot. Call it before prune forgets them.
func (p *replyProjection) earlier(s *replyChunk) []replyTurn {
	ordinals := map[string]int64{}
	item := func(i *replyItem) {
		if i.Type == "user_message" && i.ThreadID == p.threadID {
			ordinals[i.MessageID] = i.Ordinal
		}
	}
	for i := range s.Projection.Items {
		item(&s.Projection.Items[i])
	}
	for i := range s.Projection.Visible {
		item(&s.Projection.Visible[i].Item)
	}
	// T3 also records the answer to an agent's own question as a user message. Only what began a run,
	// or was queued as one before it joined another, is a question of the user.
	asked := map[string]bool{}
	for _, r := range s.Projection.Runs {
		asked[r.Prompt] = true
	}
	last, anchor := p.promptRun, p.anchor
	defer func(run string) { p.promptRun, p.anchor = run, anchor }(last)
	out := []replyTurn{}
	size := 0
	for _, m := range slices.Backward(s.Projection.Messages) {
		if m.ThreadID != p.threadID || m.Role != "user" || !asked[m.ID] || m.RunID == "" {
			continue
		}
		// A question that was asked after this one isn't history.
		if at := ordinals[m.ID]; anchor != 0 && at > anchor {
			continue
		}
		text, err := newReplyText(m.Text)
		if err != nil {
			continue
		}
		var t replyTurn
		t.Question, _ = text.markdown(false)
		t.Question, _, _ = strings.Cut(t.Question, appNote)
		if m.ID == p.promptID {
			p.question = t.Question
			continue
		}
		// Two questions of one run share its answer, which belongs to the later one.
		if m.RunID != last {
			p.promptRun, p.anchor = m.RunID, ordinals[m.ID]
			if r := p.reply(true); r != nil {
				t.Text, t.Truncated = r.text.markdown(false)
			}
			t.Steps = p.progress()
			last = m.RunID
		}
		raw, _ := json.Marshal(t)
		if size += len(raw); size > historyLimit || len(out) == historyTurns {
			break
		}
		out = append(out, t)
	}
	slices.Reverse(out)
	return out
}

// quickPicture returns one picture that an answer shows. Only pictures that T3 itself can read.
func (d *daemon) quickPicture(ctx context.Context, thread, file string) []byte {
	switch strings.ToLower(path.Ext(file)) {
	case ".png", ".jpg", ".jpeg", ".webp", ".gif":
	default:
		return failure(errThread)
	}
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	api, release, err := d.replyAPI(ctx, "orchestration:read", "filesystem:read")
	if err != nil {
		return failure(errUnavailable)
	}
	defer release()
	var asset struct{ RelativeURL string }
	if api.call(ctx, "assets.createUrl", map[string]any{"resource": map[string]string{"_tag": "media-file", "threadId": thread, "path": file}}, &asset) != nil ||
		!strings.HasPrefix(asset.RelativeURL, "/api/assets/") {
		return failure(errThread)
	}
	req, err := api.request(ctx, asset.RelativeURL)
	if err != nil {
		return failure(errThread)
	}
	resp, err := api.client.Do(req)
	if err != nil {
		return failure(errUnavailable)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, pictureLimit+1))
	kind, _, _ := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if err != nil || resp.StatusCode != http.StatusOK || len(data) > pictureLimit || !strings.HasPrefix(kind, "image/") {
		return failure(errThread)
	}
	var out bytes.Buffer
	out.WriteString(`{"picture":"`)
	out.WriteString(base64.StdEncoding.EncodeToString(data))
	out.WriteString("\"}\n")
	return out.Bytes()
}
