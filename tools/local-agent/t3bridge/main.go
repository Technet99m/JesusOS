// Command t3bridge lets the JesusOS assistant list, create and open threads in the
// T3 Code 0.1.18 server that runs on this phone under the same private UID.
//
// It reads one JSON request from stdin and writes one JSON line to stdout. It never
// sends a prompt, starts a run or signs in to a provider, and it reports failures only
// as fixed codes. See README.md for the contract.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"os"
	"os/signal"
	"regexp"
	"runtime"
	"strings"
	"syscall"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	maxRequest = 16 << 10
	maxTitle   = 200 // runes
	totalTime  = 120 * time.Second
)

// code is a fixed error. Underlying errors are dropped, because they could quote
// credentials, paths or private text.
type code string

func (c code) Error() string { return string(c) }

const (
	errRequest     code = "bad_request"
	errConfig      code = "bad_config"
	errUnavailable code = "server_unavailable"
	errUntrusted   code = "server_untrusted"
	errAuth        code = "auth_failed"
	errProject     code = "project_failed"
	errNotFound    code = "thread_not_found"
	errThread      code = "thread_failed"
	errTimeout     code = "timeout"
	errInternal    code = "internal"
)

type request struct {
	Operation string `json:"operation"`
	ThreadID  string `json:"threadId"`
	Title     string `json:"title"`
}

type thread struct {
	ID    string `json:"id"`
	Title string `json:"title"`
}

type message struct {
	Role string `json:"role"`
	Text string `json:"text"`
}

type response struct {
	Project  string     `json:"project"`
	Threads  []thread   `json:"threads"`
	Selected string     `json:"selected,omitempty"`
	Messages *[]message `json:"messages,omitempty"`
}

func main() {
	// Pdeathsig follows the thread that started the child, so keep main on one thread.
	runtime.LockOSThread()
	syscall.Umask(0o077)
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT, syscall.SIGHUP)
	ctx, cancel := context.WithTimeout(ctx, totalTime)
	res, err := handle(ctx, os.Stdin)
	if err != nil && ctx.Err() != nil {
		err = errTimeout
	}
	cancel()
	stop()
	if err != nil {
		var c code
		if !errors.As(err, &c) {
			c = errInternal
		}
		writeLine(os.Stdout, map[string]string{"error": string(c)})
		os.Exit(1)
	}
	if writeLine(os.Stdout, res) != nil {
		os.Exit(1)
	}
}

func writeLine(w io.Writer, v any) error {
	enc := json.NewEncoder(w)
	enc.SetEscapeHTML(false)
	return enc.Encode(v)
}

func handle(ctx context.Context, in io.Reader) (*response, error) {
	if len(os.Args) != 1 {
		return nil, errRequest
	}
	req, err := readRequest(in)
	if err != nil {
		return nil, err
	}
	cfg, err := loadConfig(os.Getenv)
	if err != nil {
		return nil, err
	}
	return run(ctx, cfg, req)
}

// Thread ids are UUIDs, or T3's own "thread:..." form.
var threadID = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9:_-]{0,199}$`)

func readRequest(in io.Reader) (request, error) {
	var req request
	b, err := io.ReadAll(io.LimitReader(in, maxRequest+1))
	if err != nil || len(b) > maxRequest || !utf8.Valid(b) {
		return req, errRequest
	}
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.DisallowUnknownFields()
	if dec.Decode(&req) != nil {
		return req, errRequest
	}
	if _, err := dec.Token(); err != io.EOF {
		return req, errRequest
	}
	switch req.Operation {
	case "list":
	case "new":
		req.Title = cleanTitle(req.Title)
		if utf8.RuneCountInString(req.Title) > maxTitle {
			return req, errRequest
		}
	case "open":
		if !threadID.MatchString(req.ThreadID) {
			return req, errRequest
		}
	default:
		return req, errRequest
	}
	return req, nil
}

// cleanTitle makes a title one line without control or invisible formatting characters.
func cleanTitle(s string) string {
	s = strings.Map(func(r rune) rune {
		switch {
		case unicode.IsSpace(r):
			return ' '
		case unicode.IsControl(r) || unicode.Is(unicode.Cf, r):
			return -1
		}
		return r
	}, s)
	return strings.Join(strings.Fields(s), " ")
}
