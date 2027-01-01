// An interactive run belongs to the chat turn that started it. MCP tells a server
// about a cancelled call, but not that a turn was interrupted or ended between two
// calls. Codex appends both to the thread's rollout file, so a run follows that.
// Codex's Stop and Interrupt hooks would miss turns that end with an error.
package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"syscall"
	"time"
)

const (
	turnWait  = time.Second // For Codex to have written the start of the turn.
	turnEvery = 200 * time.Millisecond
	turnRetry = time.Second
	turnGrace = 10 * time.Minute // Android ends every run by itself well before, unless the user is asked again and again.
	maxPrefix = 64 << 10         // The rest of a line, such as an image or answer, is skipped.
)

var errTurn = errors.New("turn cannot be followed")

// turn names one turn of one chat thread. Codex sets it, never the model.
type turn struct{ thread, id string }

func turnOf(meta json.RawMessage) turn {
	var fields struct {
		Thread string `json:"threadId"`
		Codex  struct {
			Turn string `json:"turn_id"`
		} `json:"x-codex-turn-metadata"`
	}
	if json.Unmarshal(meta, &fields) != nil || !uuid.MatchString(fields.Thread) || !uuid.MatchString(fields.Codex.Turn) {
		return turn{}
	}
	return turn{fields.Thread, fields.Codex.Turn}
}

// callOf identifies one tool call by Codex's IDs, without showing them. Nothing else has the same one, not even
// another call for the same task. jesusd finds the call in T3's record of the turn: see phoneCallID in its reply_log.go.
func callOf(t turn, meta json.RawMessage) string {
	var fields struct {
		Call string `json:"callId"`
	}
	if t == (turn{}) || json.Unmarshal(meta, &fields) != nil || fields.Call == "" {
		return ""
	}
	return fmt.Sprintf("%x", sha256.Sum256([]byte(t.id+"/"+fields.Call)))
}

// codexHome is where this process's Codex keeps its state.
func codexHome() string {
	if home := os.Getenv("CODEX_HOME"); home != "" {
		return home
	}
	return filepath.Join(os.Getenv("HOME"), ".codex")
}

// turnLog reads a rollout file as Codex appends to it.
type turnLog struct {
	file           *os.File
	id             string
	offset         int64
	line           []byte // The start of the line that is not complete yet.
	started, ended bool
}

func openLog(path, id string) (*turnLog, error) {
	// O_NONBLOCK only matters for something that is not a regular file.
	file, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, err
	}
	if st, err := file.Stat(); err != nil || !st.Mode().IsRegular() {
		file.Close()
		return nil, errTurn
	}
	return &turnLog{file: file, id: id}, nil
}

// over reads what is new and reports whether the turn has ended. A file that can
// no longer be followed counts as the end.
func (l *turnLog) over() bool {
	st, err := l.file.Stat()
	if err != nil || st.Size() < l.offset || st.Sys().(*syscall.Stat_t).Nlink == 0 {
		l.ended = true
	}
	if l.ended || st.Size() == l.offset {
		return l.ended
	}
	chunk := make([]byte, 64<<10)
	for !l.ended {
		n, err := l.file.ReadAt(chunk, l.offset)
		l.offset += int64(n)
		l.feed(chunk[:n])
		if err == io.EOF {
			break
		}
		l.ended = l.ended || err != nil
	}
	return l.ended
}

func (l *turnLog) feed(data []byte) {
	for len(data) > 0 {
		part, rest, whole := bytes.Cut(data, []byte("\n"))
		l.line = append(l.line, part[:min(len(part), maxPrefix-len(l.line))]...)
		if whole {
			l.event(l.line)
			l.line = l.line[:0]
		}
		data = rest
	}
}

func (l *turnLog) event(line []byte) {
	if !bytes.Contains(line, []byte(`"event_msg"`)) {
		return
	}
	switch kind, id := turnEvent(line); kind {
	case "task_started", "turn_started":
		// A thread runs one turn at a time, so another start also means the end.
		l.ended = l.ended || l.started && id != l.id
		l.started = l.started || id == l.id
	case "task_complete", "turn_complete", "turn_aborted":
		l.ended = l.ended || id == l.id || l.started && id == ""
	}
}

// turnEvent returns the type and turn of an event. The line may be cut off. It is
// parsed, because chat text inside it can look like an event.
func turnEvent(line []byte) (kind, id string) {
	var item string
	decoder := json.NewDecoder(bytes.NewReader(line))
	fields(decoder, func(key string) error {
		switch key {
		case "type":
			return decoder.Decode(&item)
		case "payload":
			return fields(decoder, func(key string) error {
				switch key {
				case "type":
					return decoder.Decode(&kind)
				case "turn_id":
					return decoder.Decode(&id)
				}
				return decoder.Decode(new(json.RawMessage))
			})
		}
		return decoder.Decode(new(json.RawMessage))
	})
	if item != "event_msg" {
		return "", ""
	}
	return kind, id
}

// fields calls value for each key of an object. It must read the value.
func fields(decoder *json.Decoder, value func(key string) error) error {
	if open, err := decoder.Token(); err != nil || open != json.Delim('{') {
		return errTurn
	}
	for decoder.More() {
		key, err := decoder.Token()
		if err != nil {
			return err
		}
		if err := value(key.(string)); err != nil {
			return err
		}
	}
	_, err := decoder.Token()
	return err
}

// followTurn finds the file with the running turn t. A thread can have several files
// after a revert, and the first turn of a thread may only just have been written.
func followTurn(ctx context.Context, home string, t turn) (*turnLog, error) {
	if t == (turn{}) || home == "" {
		return nil, errTurn
	}
	ctx, cancel := context.WithTimeout(ctx, turnWait)
	defer cancel()
	logs := map[string]*turnLog{}
	var found *turnLog
	defer func() {
		for _, l := range logs {
			if l != found {
				l.file.Close()
			}
		}
	}()
	for {
		for _, end := range []string{".jsonl", "_*.jsonl"} {
			names, _ := fs.Glob(os.DirFS(home), "sessions/*/*/*/rollout-*-"+t.thread+end)
			for _, name := range names {
				if logs[name] == nil {
					l, err := openLog(filepath.Join(home, name), t.id)
					if err != nil {
						continue
					}
					logs[name] = l
				}
				if logs[name].over() {
					if logs[name].started {
						return nil, errTurn
					}
				} else if logs[name].started {
					found = logs[name]
					return found, nil
				}
			}
		}
		select {
		case <-time.After(turnEvery):
		case <-ctx.Done():
			return nil, errTurn
		}
	}
}

// watch gives the phone back once the turn of a run has ended. Its context ends when
// another run replaces this one or the client is gone.
func (s *server) watch(ctx context.Context, l *turnLog, t turn) {
	defer l.file.Close()
	for !l.over() {
		select {
		case <-time.After(turnEvery):
		case <-ctx.Done():
			return
		}
	}
	for limit := time.Now().Add(turnGrace); time.Now().Before(limit); {
		if s.endRun(ctx, t) {
			return
		}
		select {
		case <-time.After(turnRetry):
		case <-ctx.Done():
			return
		}
	}
}

// endRun reports whether nothing is left to end. A call of the ended turn is stopped
// and cancels the run by itself. The next attempt checks that this worked.
func (s *server) endRun(ctx context.Context, t turn) bool {
	s.mu.Lock()
	if s.closed || ctx.Err() != nil {
		s.mu.Unlock()
		return true
	}
	if s.current != nil {
		if s.current.turn == t {
			s.current.cancel()
		}
		s.mu.Unlock()
		return false
	}
	// A call that comes now waits for this, because nothing else of the user is running.
	ending := make(chan struct{})
	s.ending = ending
	s.workers.Add(1)
	s.mu.Unlock()
	defer s.workers.Done()
	s.cancelRun()
	ended := !s.open
	s.mu.Lock()
	s.ending = nil
	s.mu.Unlock()
	close(ending)
	return ended
}
