package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

// scratch is not removed: the caller chooses TMPDIR and keeps or clears it.
func scratch(t *testing.T) string {
	t.Helper()
	dir, err := os.MkdirTemp("", "jesusd-test-")
	if err != nil {
		t.Fatal(err)
	}
	return dir
}

func TestAllowed(t *testing.T) {
	const label = "u:r:jesus_client:s0"
	for _, l := range []string{label, label + ":c512,c768", label + ":c12,c256,c512,c768", label + ":c0.c1023"} {
		if !allowed(10000, l) || !allowed(19999, l) {
			t.Errorf("refused %s", l)
		}
	}
	for _, uid := range []uint32{0, 1000, 2000, 5901, 9999, 20000, 99000, 1010000, 1<<32 - 1} {
		if allowed(uid, label) {
			t.Errorf("accepted uid %d", uid)
		}
	}
	for _, l := range []string{"", "u:r:jesus_client", "u:r:jesus_client:s0\x00", label + "\n", label + ":", label + ":c1,",
		label + ":x1", label + "-s0", "u:r:jesus_client:s1", "u:r:jesus_client2:s0", "u:r:jesus_runtime:s0",
		"u:r:untrusted_app:s0:c1", "xu:r:jesus_client:s0", "u:object_r:jesus_client:s0", "unconfined"} {
		if allowed(10000, l) {
			t.Errorf("accepted %q", l)
		}
	}
}

// listen serves on a random abstract name.
func listen(t *testing.T, s *service) func() *net.UnixConn {
	t.Helper()
	l, err := net.Listen("unix", "@jesusd-test-"+secret()[:16])
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go s.serve(l)
	return func() *net.UnixConn {
		c, err := net.Dial("unix", l.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		c.SetDeadline(time.Now().Add(20 * time.Second))
		t.Cleanup(func() { c.Close() })
		return c.(*net.UnixConn)
	}
}

func anyone(*net.UnixConn) bool { return true }

func answer(c net.Conn) string {
	b, _ := io.ReadAll(c)
	return string(b)
}

const listing = `{"project":"This phone","threads":[]}` + "\n"

// The test itself is a stranger: wrong UID, or no SELinux label.
func TestStrangerGetsNothing(t *testing.T) {
	var calls atomic.Int32
	dial := listen(t, newService(trusted, func(context.Context, string, []byte) []byte {
		calls.Add(1)
		return []byte(listing)
	}))
	for range 3 * maxClients { // more than the slots, so strangers cannot fill them
		c := dial()
		io.WriteString(c, `{"operation":"list"}`+"\n")
		if got := answer(c); got != "" {
			t.Fatalf("answered %q", got)
		}
	}
	if calls.Load() != 0 {
		t.Fatal("ran a stranger's request")
	}
}

func TestRequests(t *testing.T) {
	var calls atomic.Int32
	dial := listen(t, newService(anyone, func(_ context.Context, op string, line []byte) []byte {
		calls.Add(1)
		return append([]byte(op+"|"), line...)
	}))
	pad := func(n int) string { // one request of n bytes with its newline
		s := `{"operation":"new","title":"`
		return s + strings.Repeat("x", n-len(s)-3) + "\"}\n"
	}
	for _, in := range []string{`{"operation":"list","threadId":"","title":""}` + "\n",
		`{"operation":"quickHistory"}` + "\n", `{"operation":"quickSupport"}` + "\n",
		`{"operation":"quickPromote","threadId":"a"}` + "\n", `{"operation":"quickPicture","threadId":"a","path":"b.png"}` + "\n",
		`{"operation":"open","threadId":"a"}` + "\n", pad(maxRequest)} {
		c := dial()
		half := len(in) / 2 // requests may arrive in pieces
		io.WriteString(c, in[:half])
		time.Sleep(20 * time.Millisecond)
		io.WriteString(c, in[half:])
		if _, got, _ := strings.Cut(answer(c), "|"); got != in {
			t.Errorf("%.60q changed or refused: %.60q", in, got)
		}
	}
	calls.Store(0)
	for _, in := range []string{"\n", "[]\n", "null\n", "{}\n", `{"operation":"send"}` + "\n", `{"operation":"list","x":1}` + "\n",
		`{"operation":"list"} {}` + "\n", `{"operation":"list"}` + "\n" + `{"operation":"new"}` + "\n",
		`{"operation":["list"]}` + "\n", "{\"operation\":\"new\",\"title\":\"\xff\"}\n",
		`{"operation":"quickHistory","threadId":"a"}` + "\n", `{"operation":"quickPromote"}` + "\n",
		`{"operation":"quickPromote","threadId":"../other"}` + "\n", `{"operation":"quickPromote","threadId":"a","path":"b"}` + "\n",
		`{"operation":"quickPicture","threadId":"a"}` + "\n", `{"operation":"quickPicture","path":"b.png"}` + "\n",
		pad(maxRequest + 1), strings.Repeat("x", 1<<20), strings.Repeat("[", maxRequest-1) + "\n"} {
		c := dial()
		go io.WriteString(c, in)
		if got := answer(c); got != string(failure(errRequest)) {
			t.Errorf("%.60q: %q", in, got)
		}
	}
	c := dial() // ends without a newline
	io.WriteString(c, `{"operation":"list"}`)
	c.CloseWrite()
	if got := answer(c); got != string(failure(errRequest)) {
		t.Errorf("unfinished: %q", got)
	}
	if calls.Load() != 0 {
		t.Error("ran a bad request")
	}
}

func TestSlowClientsAreCutOffAndLimited(t *testing.T) {
	dial := listen(t, newService(anyone, func(context.Context, string, []byte) []byte { return []byte(listing) }))
	begin := time.Now()
	var slow []*net.UnixConn
	for range maxClients {
		c := dial()
		c.Write([]byte("{"))
		slow = append(slow, c)
	}
	if got := answer(dial()); got != string(failure(errUnavailable)) {
		t.Errorf("over the limit: %q", got)
	}
	go func() { // bytes that keep coming do not extend the time
		for range 100 {
			slow[0].Write([]byte(" "))
			time.Sleep(100 * time.Millisecond)
		}
	}()
	for _, c := range slow {
		if got := answer(c); got != string(failure(errRequest)) {
			t.Errorf("slow: %q", got)
		}
	}
	if d := time.Since(begin); d < requestTime/2 || d > requestTime+3*time.Second {
		t.Errorf("cut off after %v", d)
	}
	c := dial()
	io.WriteString(c, `{"operation":"list"}`+"\n")
	if got := answer(c); got != listing {
		t.Errorf("not recovered: %q", got)
	}
}

func TestOneAtATimeAndNoAbandonedWrites(t *testing.T) {
	var running, calls atomic.Int32
	started, release := make(chan struct{}, 9), make(chan struct{})
	s := newService(anyone, func(context.Context, string, []byte) []byte {
		if running.Add(1) != 1 {
			t.Error("two requests at once")
		}
		calls.Add(1)
		started <- struct{}{}
		<-release
		running.Add(-1)
		return []byte(listing)
	})
	s.queue = time.Second
	dial := listen(t, s)
	ask := func() *net.UnixConn {
		c := dial()
		io.WriteString(c, `{"operation":"new"}`+"\n")
		return c
	}
	first := ask()
	<-started
	// This one waits too long, and is told so without having run.
	if got := answer(ask()); got != string(failure(errUnavailable)) {
		t.Fatalf("%q", got)
	}
	left, half := ask(), ask()
	half.CloseWrite() // still there, only finished sending
	time.Sleep(100 * time.Millisecond)
	left.Close()
	close(release)
	if answer(first) != listing || answer(half) != listing {
		t.Error("waiting client not served")
	}
	time.Sleep(100 * time.Millisecond)
	if n := calls.Load(); n != 2 {
		t.Errorf("%d calls, want 2", n)
	}
}

func TestReply(t *testing.T) {
	long := func(n int) string { // one valid line of n bytes
		s := `{"project":"p","threads":[],"messages":"`
		return s + strings.Repeat("x", n-len(s)-3) + "\"}\n"
	}
	for _, c := range []struct {
		op, out string
		success bool
		want    string
	}{
		{"list", listing, true, listing},
		{"open", long(maxResponse), true, long(maxResponse)},
		{"open", long(maxResponse + 1), true, ""},
		{"list", "", true, ""},
		{"list", strings.TrimSpace(listing), true, ""},
		{"list", listing + listing, true, ""},
		{"list", "PRIVATE\n", false, ""},
		{"list", "{}\n", true, ""},
		{"list", listing, false, ""},
		{"list", `{"error":"PRIVATE"}` + "\n", false, ""},
		{"list", `{"error":"timeout"}` + "\n", true, ""},
		{"list", `{"error":"timeout","detail":"PRIVATE"}` + "\n", false, `{"error":"timeout"}` + "\n"},
		{"list", string(failure(errUnavailable)), false, string(failure(errUnavailable))},
		{"new", string(failure(errUnavailable)), false, string(failure(errThread))},
	} {
		out := &capped{}
		io.Copy(out, strings.NewReader(c.out))
		if c.want == "" {
			c.want = string(failure(errInternal))
		}
		if got := string(reply(c.op, out, c.success)); got != c.want {
			t.Errorf("%s %.60q: %.60q", c.op, c.out, got)
		}
	}
	out := &capped{}
	io.Copy(out, io.LimitReader(zeros{}, 3*maxResponse))
	if out.b.Len() != maxResponse+1 {
		t.Errorf("kept %d bytes", out.b.Len())
	}
}

type zeros struct{}

func (zeros) Read(p []byte) (int, error) { return len(p), nil }

func TestPrepare(t *testing.T) {
	home := scratch(t)
	d := &daemon{}
	if err := d.prepare(home); err != nil {
		t.Fatal(err)
	}
	settings := filepath.Join(d.base, "userdata/settings.json")
	if b, _ := os.ReadFile(settings); string(b) != `{"defaultAppearance":"system","defaultRuntimeMode":"approval-required","defaultTheme":"jesusos","enableProviderUpdateChecks":false,"hiddenThreadTags":["jesusos-quick-chat"],"hideTaggedThreads":true}` {
		t.Fatalf("%s", b)
	}
	os.WriteFile(settings, []byte(`{"custom":{"enabled":true}}`), 0o600)
	if err := d.prepare(home); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(settings); string(b) != `{"custom":{"enabled":true},"defaultRuntimeMode":"approval-required"}` {
		t.Fatal("settings migration")
	}
	os.WriteFile(settings, []byte(`{"defaultRuntimeMode":"full-access"}`), 0o600)
	if err := d.prepare(home); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(settings); string(b) != `{"defaultRuntimeMode":"full-access"}` {
		t.Fatal("overwrote settings")
	}
	os.Chmod(d.work, 0o750)
	if d.prepare(home) == nil {
		t.Error("accepted a shared directory")
	}
	other := scratch(t)
	os.Symlink(d.base, filepath.Join(other, "t3"))
	if d.prepare(other) == nil || d.prepare(filepath.Join(other, "t3")) == nil || d.prepare(other+"/none") == nil {
		t.Error("accepted a link or a missing directory")
	}
}

func script(t *testing.T, body string) string {
	t.Helper()
	path := filepath.Join(scratch(t), "program")
	if err := os.WriteFile(path, []byte("#!/bin/sh\n"+body), 0o700); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestStartFollowsContract(t *testing.T) {
	d := &daemon{}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	d.t3 = script(t, `/usr/bin/env > "$HOME/env"; /bin/cat > "$HOME/stdin"; echo "$@" > "$HOME/args"; echo PRIVATE; echo PRIVATE >&2`)
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	<-d.exited
	read := func(name string) string { b, _ := os.ReadFile(filepath.Join(d.home, name)); return string(b) }
	var boot map[string]any
	if in := read("stdin"); json.Unmarshal([]byte(in), &boot) != nil || strings.Count(in, "\n") != 1 || len(boot) != 9 {
		t.Fatal("bad bootstrap")
	}
	a := boot["desktopBootstrapToken"].(string)
	if boot["mode"] != "desktop" || boot["noBrowser"] != true || boot["port"] != float64(d.port) || boot["host"] != "127.0.0.1" ||
		len(a) != 64 || boot["desktopBootstrapSecret"] != a || boot["desktopReadinessSecret"] != d.secret || a == d.secret ||
		boot["tailscaleServeEnabled"] != false || boot["tailscaleServePort"] != float64(443) {
		t.Error("bootstrap differs from the contract")
	}
	if got := read("args"); !strings.HasPrefix(got, "serve --mode web --host 127.0.0.1 --port ") ||
		!strings.HasSuffix(got, " --base-dir "+d.base+" --no-browser --bootstrap-fd 0\n") {
		t.Error(got)
	}
	env := read("env")
	for _, want := range []string{"LD_LIBRARY_PATH=/product/bin/jos\n", "PATH=/product/bin/jos:/system/bin\n", "HOME=" + d.home + "\n",
		"SHELL=/system/bin/sh\n", "TMPDIR=" + d.home + "/tmp\n", "T3CODE_TELEMETRY_ENABLED=false\n", "DO_NOT_TRACK=1\n"} {
		if !strings.Contains(env, want) {
			t.Errorf("missing %s", want)
		}
	}
	if strings.Contains(env, d.secret) || strings.Contains(read("args"), d.secret) {
		t.Error("secret outside the pipe")
	}
}

func TestReadyRetriesOnlyWhileStarting(t *testing.T) {
	for body, want := range map[string]string{
		`echo x >> "$HOME/calls"; if [ $(/usr/bin/wc -l < "$HOME/calls") -lt 3 ]; then echo '{"error":"server_unavailable"}'; exit 1; fi; echo '{"project":"This phone","threads":[]}'`: "",
		`echo x >> "$HOME/calls"; echo '{"error":"server_untrusted"}'; exit 1`:   "server refused: server_untrusted",
		`echo x >> "$HOME/calls"; echo PRIVATE; echo PRIVATE >&2`:                "server refused: internal",
		`echo x >> "$HOME/calls"; echo '{"error":"server_unavailable"}'; exit 1`: "server not ready",
	} {
		d := &daemon{exited: make(chan struct{}), bridge: script(t, body)}
		if err := d.prepare(scratch(t)); err != nil {
			t.Fatal(err)
		}
		if want == "server not ready" { // the server dies meanwhile
			time.AfterFunc(time.Second, func() { close(d.exited) })
		}
		got := ""
		if err := d.ready(context.Background()); err != nil {
			got = err.Error()
		}
		if got != want {
			t.Errorf("%q, want %q", got, want)
		}
		calls, _ := os.ReadFile(filepath.Join(d.home, "calls"))
		if n := bytes.Count(calls, []byte("x")); want == "" && n != 3 || strings.HasPrefix(want, "server refused") && n != 1 {
			t.Errorf("%q: %d calls", want, n)
		}
	}
}

// TestRealServer needs JESUSD_T3 and JESUSD_BRIDGE. Run it in a network namespace with
// only loopback. See README.md.
func TestRealServer(t *testing.T) {
	d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
	if d.t3 == "" || d.bridge == "" {
		t.Skip("JESUSD_T3 and JESUSD_BRIDGE are not set")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 {
		t.Fatal("run this in a network namespace with only loopback")
	}
	home := scratch(t)
	begin := func() func(string) string {
		if err := d.prepare(home); err != nil {
			t.Fatal(err)
		}
		if err := d.start(); err != nil {
			t.Fatal(err)
		}
		at := time.Now()
		if err := d.ready(context.Background()); err != nil {
			t.Fatal(err)
		}
		t.Logf("ready after %v", time.Since(at))
		dial := listen(t, newService(anyone, d.call))
		return func(in string) string {
			c := dial()
			io.WriteString(c, in+"\n")
			return answer(c)
		}
	}
	ask := begin()
	if got := ask(`{"operation":"list"}`); got != listing {
		t.Fatalf("%s", got)
	}
	var made struct {
		Selected string
		Threads  []struct{ ID, Title string }
	}
	if json.Unmarshal([]byte(ask(`{"operation":"new","title":"Groceries <&> ✓"}`)), &made) != nil ||
		len(made.Threads) != 1 || made.Threads[0].Title != "Groceries <&> ✓" || made.Selected != made.Threads[0].ID {
		t.Fatalf("%+v", made)
	}
	if got := ask(`{"operation":"open","threadId":"missing"}`); got != `{"error":"thread_not_found"}`+"\n" {
		t.Error(got)
	}
	d.stop()
	ask = begin() // the same data after a restart
	defer d.stop()
	if got := ask(`{"operation":"open","threadId":"` + made.Selected + `"}`); !strings.Contains(got, `"selected":"`+made.Selected+`"`) {
		t.Error(got)
	}
	d.server.Process.Signal(syscall.SIGKILL)
	select {
	case <-d.exited:
	case <-time.After(5 * time.Second):
		t.Error("server exit not noticed")
	}
}

func TestSavedAccountIndicator(t *testing.T) {
	d := &daemon{home: scratch(t)}
	dial := listen(t, newService(anyone, d.operations(nil)))
	check := func(input, expected string) {
		t.Helper()
		c := dial()
		if _, err := io.WriteString(c, input+"\n"); err != nil {
			t.Fatal(err)
		}
		if got := answer(c); got != expected+"\n" {
			t.Fatalf("unexpected account indicator %q", got)
		}
	}
	const request = `{"operation":"account","threadId":"","title":""}`
	const empty = `{"signedIn":false}`
	check(request, empty)
	check(`{"operation":"account","threadId":"extra"}`, `{"error":"bad_request"}`)
	check(`{"operation":"account","title":"extra"}`, `{"error":"bad_request"}`)
	a := account{home: d.home}
	if err := os.Mkdir(a.codexHome(), 0700); err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(a.codexHome(), "auth.json")
	if err := os.WriteFile(file, []byte("placeholder"), 0600); err != nil {
		t.Fatal(err)
	}
	check(request, `{"signedIn":true}`)
	if err := os.Chmod(file, 0644); err != nil {
		t.Fatal(err)
	}
	check(request, empty)
}
