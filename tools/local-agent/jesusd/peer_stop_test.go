package main

import (
	"bufio"
	"context"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"slices"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

func peerStopSocket(t *testing.T, w http.ResponseWriter, r *http.Request) (net.Conn, *bufio.ReadWriter) {
	conn, rw, err := w.(http.Hijacker).Hijack()
	if err != nil {
		t.Error(err)
		return nil, nil
	}
	key := sha1.Sum([]byte(r.Header.Get("Sec-Websocket-Key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
	fmt.Fprintf(conn, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n",
		base64.StdEncoding.EncodeToString(key[:]))
	return conn, rw
}

func peerStopWrite(conn net.Conn, message any) {
	b, _ := json.Marshal(message)
	conn.Write(append(binary.BigEndian.AppendUint16([]byte{0x81, 126}, uint16(len(b))), b...))
}

// peerStopRead takes one short, unfragmented client message.
func peerStopRead(r io.Reader) ([]byte, error) {
	var head [2]byte
	if _, err := io.ReadFull(r, head[:]); err != nil {
		return nil, err
	}
	size := int(head[1] & 127)
	if size == 126 {
		var wide [2]byte
		if _, err := io.ReadFull(r, wide[:]); err != nil {
			return nil, err
		}
		size = int(binary.BigEndian.Uint16(wide[:]))
	}
	b := make([]byte, 4+size)
	if _, err := io.ReadFull(r, b); err != nil {
		return nil, err
	}
	for i := range b[4:] {
		b[4+i] ^= b[i%4]
	}
	return b[4:], nil
}

type peerStopCommand struct{ Type, ThreadID, RunID string }

// peerStop has a phone T3 that streams one running reply, and the other
// machine that receives the attachment client's commands.
type peerStop struct {
	target   *replyTarget
	opened   chan struct{} // the reply is streaming
	stopped  chan struct{} // the other machine accepted Stop
	tokens   chan string   // sent to the other machine
	commands chan peerStopCommand
	local    atomic.Int32 // requests to the phone's T3
	status   int          // answered by the other machine, 0 to accept
	during   func()       // runs before that answer
}

func newPeerStop(t *testing.T) *peerStop {
	t.Helper()
	f := &peerStop{opened: make(chan struct{}, 1), stopped: make(chan struct{}, 1), tokens: make(chan string, 8), commands: make(chan peerStopCommand, 8)}
	local := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if f.local.Add(1) > 1 || r.URL.Path != "/ws" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		conn, rw := peerStopSocket(t, w, r)
		if conn == nil {
			return
		}
		defer conn.Close()
		chunk := func(value any) {
			peerStopWrite(conn, obj{"_tag": "Chunk", "requestId": "1", "values": []any{value}})
		}
		chunk(snap(1, false, []any{runRow("run:1", "M", "running")}, nil, nil))
		f.opened <- struct{}{}
		gone := make(chan struct{})
		go func() { io.Copy(io.Discard, rw); close(gone) }()
		select {
		case <-f.stopped:
			chunk(runEvent(2, "run:1", "M", "interrupted"))
			<-gone
		case <-gone:
		}
	}))
	t.Cleanup(local.Close)
	remote := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.tokens <- r.Header.Get("Authorization")
		if f.during != nil {
			f.during()
		}
		if f.status != 0 {
			w.WriteHeader(f.status)
			return
		}
		conn, rw := peerStopSocket(t, w, r)
		if conn == nil {
			return
		}
		defer conn.Close()
		var call struct{ Payload peerStopCommand }
		b, err := peerStopRead(rw)
		if err != nil || json.Unmarshal(b, &call) != nil {
			t.Error("unreadable command")
			return
		}
		f.commands <- call.Payload
		peerStopWrite(conn, obj{"_tag": "Exit", "requestId": "1", "exit": obj{"_tag": "Success"}})
		f.stopped <- struct{}{}
	}))
	t.Cleanup(remote.Close)
	lifetime, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	route := &peerRoute{api: &replyAPI{client: remote.Client(), origin: remote.URL}, lifetime: lifetime, cancel: cancel}
	d := &daemon{base: scratch(t)}
	d.peers.route = route
	d.peers.state = peerState{EnvironmentID: "studio", ProjectID: "project", RouteID: "selection", FileToken: "old", Threads: []peerThread{{"T", true}, {"linked", false}}}
	f.target = &replyTarget{
		api: &replyAPI{client: local.Client(), origin: local.URL, token: "owner"}, daemon: d, route: route,
		// Any use of the link would reach the phone's T3 and be counted.
		bridge: &peerMCP{client: local.Client(), endpoint: local.URL + "/mcp", local: "phone"},
		env:    "studio", project: "project", peer: true, fileThread: true,
	}
	return f
}

func (f *peerStop) change(edit func(*peerHub)) {
	h := &f.target.daemon.peers
	h.mu.Lock()
	defer h.mu.Unlock()
	edit(h)
}

// stop presses Stop after the stream is open and edit has changed the link.
func (f *peerStop) stop(t *testing.T, edit func(*peerHub)) error {
	t.Helper()
	pair, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	card := os.NewFile(uintptr(pair[1]), "card")
	defer card.Close()
	file := os.NewFile(uintptr(pair[0]), "gateway")
	conn, err := net.FileConn(file)
	file.Close()
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	r := &cardRequest{EnvironmentID: "studio", ThreadID: "T", MessageID: "M", TurnID: "run:1"}
	w := &replyWriter{conn: conn.(*net.UnixConn), target: f.target, request: r}
	press := make(chan struct{})
	result := make(chan error, 1)
	go func() {
		var stopping bool
		var attempts int
		result <- w.subscribe(ctx, newReplyProjection("T", "M"), press, &stopping, &attempts)
	}()
	select {
	case <-f.opened:
	case err := <-result:
		t.Fatal("stream ended before Stop", err)
	}
	if edit != nil {
		f.change(edit)
	}
	close(press)
	err = <-result
	if ctx.Err() != nil {
		t.Fatal("Stop had no result")
	}
	if n := f.local.Load(); n != 1 {
		t.Error("Stop fell back to the link", n)
	}
	return err
}

func (f *peerStop) sent() []string {
	var tokens []string
	for {
		select {
		case token := <-f.tokens:
			tokens = append(tokens, token)
		default:
			return tokens
		}
	}
}

func TestPeerStopUsesCurrentToken(t *testing.T) {
	for name, edit := range map[string]func(*peerHub){
		"same":          nil,
		"paired again":  func(h *peerHub) { h.state.FileToken = "new" },
		"first pairing": func(h *peerHub) { h.state.FileToken = "new" },
	} {
		t.Run(name, func(t *testing.T) {
			f := newPeerStop(t)
			want := "Bearer new"
			if edit == nil {
				want = "Bearer old"
			}
			if name == "first pairing" {
				f.change(func(h *peerHub) { h.state.FileToken = "" })
			}
			if err := f.stop(t, edit); err != nil {
				t.Fatal(err)
			}
			if got := f.sent(); !slices.Equal(got, []string{want}) {
				t.Fatal("wrong session", got)
			}
			if got := <-f.commands; got != (peerStopCommand{"run.interrupt", "T", "run:1"}) {
				t.Fatal("wrong command", got)
			}
		})
	}
}

func TestPeerStopWithoutAuthority(t *testing.T) {
	for name, edit := range map[string]func(*peerHub){
		"expired":       func(h *peerHub) { h.state.FileToken = "" },
		"unlinking":     func(h *peerHub) { h.state.Removing = true },
		"unlinked":      func(h *peerHub) { h.state, h.route = peerState{}, nil },
		"other route":   func(h *peerHub) { route := *h.route; h.route = &route },
		"other machine": func(h *peerHub) { h.state.EnvironmentID = "laptop" },
		"other project": func(h *peerHub) { h.state.ProjectID = "garden" },
		"forgotten":     func(h *peerHub) { h.state.Threads = nil },
		"link thread":   func(h *peerHub) { h.state.Threads = []peerThread{{"T", false}} },
	} {
		t.Run(name, func(t *testing.T) {
			f := newPeerStop(t)
			if err := f.stop(t, edit); err != refused {
				t.Fatal(err)
			}
			if got := f.sent(); len(got) != 0 {
				t.Fatal("Stop left the phone", got)
			}
		})
	}
}

func TestPeerStopRefusals(t *testing.T) {
	again := func(h *peerHub) { h.state.FileToken = "new" }
	for name, test := range map[string]struct {
		status       int
		before       func(*peerHub)
		during       func(*peerHub)
		token, after string
	}{
		"forbidden":                    {http.StatusForbidden, nil, nil, "old", "old"},
		"expired":                      {http.StatusUnauthorized, nil, nil, "old", ""},
		"new one expired":              {http.StatusUnauthorized, again, nil, "new", ""},
		"paired again during Stop":     {http.StatusUnauthorized, nil, again, "old", "new"},
		"forbidden while pairing anew": {http.StatusForbidden, nil, again, "old", "new"},
	} {
		t.Run(name, func(t *testing.T) {
			f := newPeerStop(t)
			f.status = test.status
			if test.during != nil {
				f.during = func() { f.change(test.during) }
			}
			if err := f.stop(t, test.before); err != refused {
				t.Fatal(err)
			}
			if got := f.sent(); !slices.Equal(got, []string{"Bearer " + test.token}) {
				t.Fatal("wrong session", got)
			}
			if state, _ := f.target.daemon.peers.snapshot(); state.FileToken != test.after {
				t.Fatalf("token %q, want %q", state.FileToken, test.after)
			}
		})
	}
}

func TestPeerFilesCopiesToken(t *testing.T) {
	f := newPeerStop(t)
	first := f.target.files("T")
	if first == nil || first.token != "old" {
		t.Fatal("no attachment client")
	}
	f.change(func(h *peerHub) { h.state.FileToken = "new" })
	if next := f.target.files("T"); next == nil || next.token != "new" || first.token != "old" || f.target.route.api.token != "" {
		t.Fatal("sessions share a token")
	}
	if f.target.files("linked") != nil || f.target.files("unknown") != nil {
		t.Fatal("attachment client reached another thread")
	}
	f.target.route.cancel()
	if f.target.files("T") != nil {
		t.Fatal("closed route kept file access")
	}
}
