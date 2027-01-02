package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"slices"
	"sync"
	"syscall"
	"testing"
	"time"
)

// What the service really writes in these cases. ReplyStreamTest of Quick Chat reads the same file, so neither side
// can be tested against a sequence that the other one never produces. Set RECORD_ANSWERS=1 to write it again.
const recordedAnswers = "../../../apps/QuickChat/tests/reply/answers.jsonl"

// answerServer is a T3 whose events and replies to commands the test decides on.
type answerServer struct {
	t        *testing.T
	mu       sync.Mutex
	events   net.Conn
	seq      int
	commands chan answerCommand
}

type answerCommand struct {
	requestID string
	conn      net.Conn
}

func (s *answerServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	conn, rw := peerStopSocket(s.t, w, r)
	if conn == nil {
		return
	}
	defer conn.Close()
	line, err := peerStopRead(rw)
	if err != nil {
		return
	}
	var m struct {
		Tag     string `json:"tag"`
		Payload struct{ RequestID string }
	}
	if json.Unmarshal(line, &m) != nil {
		s.t.Error("unexpected request")
		return
	}
	if m.Tag == "orchestration.dispatchCommand" {
		s.commands <- answerCommand{m.Payload.RequestID, conn}
	} else {
		s.mu.Lock()
		s.events, s.seq = conn, 3
		s.mu.Unlock()
		s.ask("a")
		s.send(obj{"kind": "synchronized"})
	}
	for err == nil {
		_, err = peerStopRead(rw)
	}
}

func (s *answerServer) send(values ...any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	peerStopWrite(s.events, obj{"_tag": "Chunk", "requestId": "1", "values": values})
}

func (s *answerServer) next() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.seq++
	return s.seq
}

func (s *answerServer) ask(id string) {
	s.send(event(s.next(), "runtime-request.updated", obj{"id": id, "status": "pending", "responseCapability": obj{"type": "live", "supportsFeedback": true}}),
		event(s.next(), "turn-item.updated", itemRow("item-"+id, "R", "approval_request", "waiting", 2, obj{"requestId": id, "prompt": "run " + id})))
}

func (s *answerServer) close(id string) {
	s.send(event(s.next(), "runtime-request.updated", obj{"id": id, "status": "resolved"}),
		event(s.next(), "turn-item.updated", itemRow("item-"+id, "R", "approval_request", "completed", 2, obj{"requestId": id, "prompt": "run " + id})))
}

func (s *answerServer) complete() { s.send(runEvent(s.next(), "R", "U", "completed")) }

func (s *answerServer) command(id string) answerCommand {
	s.t.Helper()
	select {
	case c := <-s.commands:
		if c.requestID != id {
			s.t.Fatalf("an answer to %s, not %s", c.requestID, id)
		}
		return c
	case <-time.After(5 * time.Second):
		s.t.Fatal("no command")
	}
	return answerCommand{}
}

func (c answerCommand) reply(tag string) {
	peerStopWrite(c.conn, obj{"_tag": "Exit", "requestId": "1", "exit": obj{"_tag": tag, "value": obj{}}})
}

type answerSnapshot struct {
	State   string
	Ask     *replyAsk
	Answers []answerStatus
}

// answerCard is the other end of the real connection to the card.
type answerCard struct {
	t    *testing.T
	conn net.Conn
	read *bufio.Reader
	kept []json.RawMessage
}

// until skips what the card might never see, and keeps the first snapshot that fits.
func (c *answerCard) until(fits func(answerSnapshot) bool) answerSnapshot {
	c.t.Helper()
	c.conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	for {
		line, err := c.read.ReadBytes('\n')
		if err != nil {
			c.t.Fatal(err)
		}
		var m answerSnapshot
		if err := json.Unmarshal(line, &m); err != nil {
			c.t.Fatal(err)
		}
		if !fits(m) {
			if terminalReply(map[string]any{"state": m.State}) {
				c.t.Fatalf("ended with %s", line)
			}
			continue
		}
		var all map[string]any
		json.Unmarshal(line, &all)
		all["seq"] = len(c.kept) + 1 // How many were skipped depends on the time.
		line, _ = json.Marshal(all)
		c.kept = append(c.kept, line)
		return m
	}
}

func (c *answerCard) decline(attempt string, ask *replyAsk) {
	line, _ := json.Marshal(map[string]any{"operation": "answer", "attempt": attempt, "id": ask.ID, "seen": ask.Seen, "decision": "decline", "feedback": "No " + ask.ID})
	if _, err := c.conn.Write(append(line, '\n')); err != nil {
		c.t.Fatal(err)
	}
}

func asks(id string) func(answerSnapshot) bool {
	return func(m answerSnapshot) bool { return m.Ask != nil && m.Ask.ID == id }
}

func says(want ...answerStatus) func(answerSnapshot) bool {
	return func(m answerSnapshot) bool { return m.Ask == nil && slices.Equal(m.Answers, want) }
}

func ends(want ...answerStatus) func(answerSnapshot) bool {
	return func(m answerSnapshot) bool { return m.State == "complete" && slices.Equal(m.Answers, want) }
}

func TestOutcomesReachTheCard(t *testing.T) {
	type result = answerStatus
	cases := []struct {
		name string
		run  func(*answerServer, *answerCard)
	}{
		// The verdict on the first answer comes after the second one.
		{"late", func(s *answerServer, c *answerCard) {
			c.decline("attempt-a", c.until(asks("a")).Ask)
			first := s.command("a")
			s.close("a")
			s.ask("b")
			c.decline("attempt-b", c.until(asks("b")).Ask)
			second := s.command("b")
			s.close("b")
			second.reply("Success")
			c.until(says(result{"attempt-a", "a", "sending"}, result{"attempt-b", "b", "taken"}))
			first.reply("Failure")
			failed := []result{{"attempt-a", "a", "failed"}, {"attempt-b", "b", "taken"}}
			c.until(says(failed...))
			s.complete()
			c.until(ends(failed...))
		}},
		// T3 closes the request and ends the run before it even confirms the answer.
		{"fast", func(s *answerServer, c *answerCard) {
			c.decline("attempt-a", c.until(asks("a")).Ask)
			taken := s.command("a")
			s.close("a")
			s.complete()
			time.Sleep(50 * time.Millisecond)
			taken.reply("Success")
			c.until(ends(result{"attempt-a", "a", "taken"}))
		}},
		// The same, but somebody else's answer came first.
		{"refused", func(s *answerServer, c *answerCard) {
			c.decline("attempt-a", c.until(asks("a")).Ask)
			lost := s.command("a")
			s.close("a")
			s.complete()
			time.Sleep(50 * time.Millisecond)
			lost.reply("Failure")
			c.until(ends(result{"attempt-a", "a", "failed"}))
		}},
	}
	var got bytes.Buffer
	for _, each := range cases {
		t.Run(each.name, func(t *testing.T) {
			s := &answerServer{t: t, commands: make(chan answerCommand, queuedAnswers)}
			server := httptest.NewServer(s)
			defer server.Close()
			card, conn := cardPair(t)
			p := started(t)
			w := &replyWriter{conn: conn, request: &cardRequest{ThreadID: "T", MessageID: "U"},
				target:  &replyTarget{env: "phone", api: &replyAPI{client: server.Client(), origin: server.URL, token: "owner"}},
				answers: make(chan cardAnswer, queuedAnswers), answered: answerLog{changed: make(chan struct{}, 1)}}
			ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
			defer cancel()
			stop, done := make(chan struct{}), make(chan error, 1)
			go readCard(conn, w.answers, stop)
			go func() {
				var stopping bool
				var attempts int
				done <- w.subscribe(ctx, p, stop, &stopping, &attempts)
			}()
			c := &answerCard{t: t, conn: card, read: bufio.NewReader(card)}
			each.run(s, c)
			if err := <-done; err != nil {
				t.Fatal(err)
			}
			w.sending.Wait()
			line, _ := json.Marshal(map[string]any{"case": each.name, "snapshots": c.kept})
			got.Write(append(line, '\n'))
		})
	}
	if t.Failed() {
		return
	}
	if os.Getenv("RECORD_ANSWERS") != "" {
		if err := os.WriteFile(recordedAnswers, got.Bytes(), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	want, err := os.ReadFile(recordedAnswers)
	if errors.Is(err, os.ErrNotExist) {
		t.Fatal("the recording is missing")
	}
	if !bytes.Equal(want, got.Bytes()) {
		t.Fatalf("the service writes something else now:\n%s", got.Bytes())
	}
}

func cardPair(t *testing.T) (net.Conn, *net.UnixConn) {
	t.Helper()
	pair, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	var out [2]net.Conn
	for i, fd := range pair {
		file := os.NewFile(uintptr(fd), "socket")
		out[i], err = net.FileConn(file)
		file.Close()
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { out[i].Close() })
	}
	return out[0], out[1].(*net.UnixConn)
}
