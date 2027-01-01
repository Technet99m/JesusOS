package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net"
	"regexp"
	"syscall"
	"time"
	"unicode/utf8"
	"unsafe"
)

const (
	maxRequest  = 16 << 10 // with its newline
	maxResponse = 4 << 20  // with its newline
	maxClients  = 16       // every chat that runs keeps one

	requestTime = 5 * time.Second
	replyTime   = 10 * time.Second
	queueTime   = 30 * time.Second
)

// code is a fixed error of t3bridge/README.md.
type code string

const (
	errRequest     code = "bad_request"
	errUnavailable code = "server_unavailable"
	errThread      code = "thread_failed"
	errInternal    code = "internal"
	errWebMissing  code = "web_missing" // only from web
)

var knownErrors = map[code]bool{errRequest: true, "bad_config": true, errUnavailable: true,
	"server_untrusted": true, "auth_failed": true, "project_failed": true, "thread_not_found": true,
	errThread: true, "timeout": true, errInternal: true}

func failure(c code) []byte { return []byte(`{"error":"` + string(c) + `"}` + "\n") }

type service struct {
	channels peerChannels
	allow    func(*net.UnixConn) bool
	call     func(ctx context.Context, operation string, line []byte) []byte
	slots    chan struct{} // connected clients
	turn     chan struct{} // the one running request
	queue    time.Duration
	stream   func(*net.UnixConn, []byte)
	peer     func([]byte) []byte
}

func newService(allow func(*net.UnixConn) bool, call func(context.Context, string, []byte) []byte) *service {
	return &service{allow: allow, call: call, slots: make(chan struct{}, maxClients), turn: make(chan struct{}, 1), queue: queueTime}
}

// serve returns when the socket fails.
func (s *service) serve(l net.Listener) {
	for {
		c, err := l.Accept()
		if err != nil {
			return
		}
		conn, ok := c.(*net.UnixConn)
		// Strangers get no answer, and nothing that they send is read.
		if !ok || !s.allow(conn) {
			c.Close()
			continue
		}
		select {
		case s.slots <- struct{}{}:
			go func() {
				defer func() { <-s.slots }()
				s.handle(conn)
			}()
		default:
			send(conn, failure(errUnavailable)) // fits in the socket buffer
		}
	}
}

func send(conn *net.UnixConn, line []byte) {
	conn.SetWriteDeadline(time.Now().Add(replyTime))
	conn.Write(line)
	conn.Close()
}

func (s *service) handle(conn *net.UnixConn) {
	conn.SetReadDeadline(time.Now().Add(requestTime))
	operation, line, ok := readRequest(conn)
	if !ok {
		send(conn, failure(errRequest))
		return
	}
	if operation == "peerChannel" {
		s.channels.offer(conn, line)
		return
	}
	if operation == "peer" {
		if s.peer == nil {
			send(conn, failure(errUnavailable))
			return
		}
		send(conn, s.peer(line))
		return
	}
	if operation == "reply" {
		if s.stream == nil {
			send(conn, failure(errUnavailable))
			return
		}
		defer conn.Close()
		conn.SetReadDeadline(time.Time{})
		s.stream(conn, line)
		return
	}
	if operation == "login" || operation == "vision" || operation == "preflight" || operation == "phone" || operation == "manual" {
		defer conn.Close()
		_ = conn.SetReadDeadline(time.Time{})
		handleProvider(conn, operation, line)
		return
	}
	select {
	case s.turn <- struct{}{}:
	case <-time.After(s.queue):
		send(conn, failure(errUnavailable)) // it never ran, so a retry is safe
		return
	}
	// A client that gave up while waiting may ask again. Do not create its thread twice.
	if gone(conn) {
		<-s.turn
		conn.Close()
		return
	}
	// A client that leaves now does not stop the request: it may already have effects.
	out := s.call(context.Background(), operation, line)
	<-s.turn
	send(conn, out)
}

// readRequest reads one line. The bridge checks the ids and titles; this only keeps
// obvious nonsense from starting a process.
func readRequest(r io.Reader) (string, []byte, bool) {
	buf := make([]byte, 0, maxVisionRequest)
	for {
		n, err := r.Read(buf[len(buf):cap(buf)])
		if end := bytes.IndexByte(buf[len(buf):len(buf)+n], '\n'); end >= 0 {
			if end != n-1 {
				return "", nil, false // more than one request
			}
			buf = buf[:len(buf)+n]
			break
		}
		buf = buf[:len(buf)+n]
		if err != nil || len(buf) == cap(buf) {
			return "", nil, false
		}
	}
	var req struct {
		Operation string          `json:"operation"`
		Address   string          `json:"address"`
		ThreadID  string          `json:"threadId"`
		Title     string          `json:"title"`
		Question  string          `json:"question"`
		Peer      json.RawMessage `json:"peer"`
		Reply     json.RawMessage `json:"reply"`
		Frame     []byte          `json:"frame"`
		Path      string          `json:"path"`
	}
	dec := json.NewDecoder(bytes.NewReader(buf))
	dec.DisallowUnknownFields()
	if !utf8.Valid(buf) || dec.Decode(&req) != nil {
		return "", nil, false
	}
	if _, err := dec.Token(); err != io.EOF {
		return "", nil, false
	}
	if req.Operation == "peerChannel" {
		return req.Operation, buf, len(buf) <= 512 && req.Address != "" && req.Path == "" && req.Peer == nil && req.Reply == nil && req.ThreadID == "" && req.Title == "" && req.Question == "" && req.Frame == nil
	}
	if req.Operation == "quickPicture" {
		return req.Operation, buf, len(buf) <= maxRequest && routeID.MatchString(req.ThreadID) && req.Path != "" && req.Title == "" &&
			req.Address == "" && req.Peer == nil && req.Reply == nil && req.Question == "" && req.Frame == nil
	}
	if req.Address != "" || req.Path != "" {
		return "", nil, false
	}
	if req.Operation == "peer" {
		return req.Operation, buf, len(buf) <= 32<<10 && req.Peer != nil && req.Reply == nil
	}
	if req.Peer != nil {
		return "", nil, false
	}
	if req.Operation == "reply" {
		return req.Operation, buf, req.Reply != nil
	}
	if req.Reply != nil {
		return "", nil, false
	}
	if req.Operation == "vision" {
		if req.Title != "" || req.ThreadID != "" || len(req.Frame) == 0 || len(req.Frame) > 300*1024 || len(req.Question) == 0 || len(req.Question) > 16000 {
			return "", nil, false
		}
		return req.Operation, buf, true
	}
	if len(buf) > maxRequest || req.Question != "" || req.Frame != nil {
		return "", nil, false
	}
	if (req.Operation == "phone" || req.Operation == "manual") && req.Title == "" && taskID.MatchString(req.ThreadID) {
		return req.Operation, buf, true
	}
	if req.Operation == "login" && bytes.Equal(buf, []byte(`{"operation":"login"}`+"\n")) {
		return req.Operation, buf, true
	}
	if req.Operation == "account" && req.ThreadID == "" && req.Title == "" {
		return req.Operation, buf, true
	}
	if req.Operation == "web" && bytes.Equal(buf, []byte(`{"operation":"web"}`+"\n")) {
		return req.Operation, buf, true
	}
	switch req.Operation {
	case "models", "linkedModels", "quickSupport", "quickHistory":
		return req.Operation, buf, req.ThreadID == "" && req.Title == ""
	case "quickPromote":
		return req.Operation, buf, routeID.MatchString(req.ThreadID) && req.Title == ""
	case "list", "new", "open", "preflight":
		return req.Operation, buf, true
	}
	return "", nil, false
}

// capped keeps one byte more than allowed, to notice that a response is too long.
type capped struct{ b bytes.Buffer }

func (c *capped) Write(p []byte) (int, error) {
	c.b.Write(p[:min(len(p), maxResponse+1-c.b.Len())])
	return len(p), nil
}

// reply checks what the bridge wrote and turns anything unexpected into a fixed error.
func reply(operation string, out *capped, success bool) []byte {
	line := out.b.Bytes()
	var r struct {
		Error   *code            `json:"error"`
		Project *string          `json:"project"`
		Threads *json.RawMessage `json:"threads"`
	}
	if len(line) > maxResponse || bytes.IndexByte(line, '\n') != len(line)-1 || json.Unmarshal(line, &r) != nil {
		return failure(errInternal)
	}
	if success {
		if r.Error != nil || r.Project == nil || r.Threads == nil {
			return failure(errInternal)
		}
		return line
	}
	if r.Error == nil || !knownErrors[*r.Error] {
		return failure(errInternal)
	}
	// server_unavailable invites a retry, but the bridge also gives it when T3 fails
	// after the thread was created. thread_failed tells the client to list first.
	if operation == "new" && *r.Error == errUnavailable {
		return failure(errThread)
	}
	return failure(*r.Error)
}

// clientLabel is the assistant's SELinux domain, with the categories of its app and user.
var clientLabel = regexp.MustCompile(`^u:r:jesus_client:s0(:c[0-9]{1,4}([.,]c[0-9]{1,4})*)?$`)

func allowed(uid uint32, label string) bool {
	return uid >= 10000 && uid <= 19999 && clientLabel.MatchString(label)
}

// trusted asks the kernel who connected. Any failure, such as SELinux being absent, refuses.
func trusted(conn *net.UnixConn) bool {
	raw, err := conn.SyscallConn()
	if err != nil {
		return false
	}
	ok := false
	if raw.Control(func(fd uintptr) {
		cred, err := syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
		if err != nil {
			return
		}
		label, err := peerLabel(fd)
		ok = err == nil && allowed(cred.Uid, label)
	}) != nil {
		return false
	}
	return ok
}

func peerLabel(fd uintptr) (string, error) {
	var buf [256]byte
	size := uint32(len(buf))
	if _, _, e := syscall.Syscall6(syscall.SYS_GETSOCKOPT, fd, syscall.SOL_SOCKET, syscall.SO_PEERSEC,
		uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&size)), 0); e != 0 {
		return "", e
	}
	// SELinux counts one closing NUL. Any other NUL fails the match.
	return string(bytes.TrimSuffix(buf[:min(size, uint32(len(buf)))], []byte{0})), nil
}

// gone reports whether the client closed its socket. Closing only its sending side is fine.
// Go's own signals often interrupt ppoll. That says nothing about the client, and taking it
// for a departure once in the 15 minutes of a code would cancel the login.
func gone(client *net.UnixConn) bool {
	raw, err := client.SyscallConn()
	if err != nil {
		return true
	}
	const pollHup, pollErr = 0x10, 0x8
	p := struct {
		fd              int32
		events, revents int16
	}{}
	e := syscall.EINTR
	err = raw.Control(func(fd uintptr) {
		p.fd = int32(fd)
		for e == syscall.EINTR {
			var now syscall.Timespec
			_, _, e = syscall.Syscall6(syscall.SYS_PPOLL, uintptr(unsafe.Pointer(&p)), 1,
				uintptr(unsafe.Pointer(&now)), 0, 0, 0)
		}
	})
	return err != nil || e != 0 || p.revents&(pollHup|pollErr) != 0
}
