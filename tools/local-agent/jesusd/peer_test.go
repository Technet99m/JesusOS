package main

import (
	"context"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestPeerOrigin(t *testing.T) {
	for _, origin := range []string{"http://work.test", "https://name@work.test", "https://work.test/?code=secret", "https://work.test/abc", "https://127.0.0.1", "https://work.test:0", "https://work.test:70000", "https://x.localhost", "https://a b/"} {
		if _, err := peerOrigin(origin); err == nil {
			t.Error("unsafe origin")
		}
	}
	for _, origin := range []string{"https://work.test", "https://192.0.2.1:8443/"} {
		if _, err := peerOrigin(origin); err != nil {
			t.Error(err)
		}
	}
}
func fixtureDaemon(t *testing.T) *daemon {
	t.Helper()
	provider := os.Getenv("JESUSD_REPLY_FIXTURE")
	if provider == "" {
		t.Skip("needs JESUSD_REPLY_FIXTURE")
	}
	if ifs, err := net.Interfaces(); err != nil || len(ifs) != 1 || ifs[0].Flags&net.FlagLoopback == 0 {
		t.Fatal("loopback-only namespace required")
	}
	d := &daemon{t3: os.Getenv("JESUSD_T3"), bridge: os.Getenv("JESUSD_BRIDGE")}
	if err := d.prepare(scratch(t)); err != nil {
		t.Fatal(err)
	}
	cfg, _ := json.Marshal(map[string]any{"enableProviderUpdateChecks": false, "defaultRuntimeMode": "approval-required", "providers": map[string]any{"codex": map[string]string{"binaryPath": provider}}})
	if err := publish(filepath.Join(d.base, "userdata/settings.json"), cfg); err != nil {
		t.Fatal(err)
	}
	if err := d.restorePeer(); err != nil {
		t.Fatal(err)
	}
	if err := d.start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { d.stop(); d.peers.route.close() })
	if err := d.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
	return d
}
func pairCode(t *testing.T, d *daemon, scopes ...string) string {
	t.Helper()
	args := []string{"auth", "pairing", "create", "--base-dir", d.base, "--ttl", "5m", "--label", "Fixture", "--json"}
	for _, scope := range scopes {
		args = append(args, "--scope", scope)
	}
	c := exec.Command(d.t3, args...)
	c.Dir, c.Env = d.work, d.env()
	b, err := c.Output()
	var result struct{ Credential, Token string }
	if err != nil || json.Unmarshal(b, &result) != nil {
		t.Fatal("no code")
	}
	if result.Credential != "" {
		return result.Credential
	}
	if result.Token == "" {
		t.Fatal("no token")
	}
	return result.Token
}

func TestPeerCardRealServer(t *testing.T) {
	a, b := fixtureDaemon(t), fixtureDaemon(t)
	backend, _ := url.Parse(fmt.Sprintf("http://127.0.0.1:%d", b.port))
	proxy := httputil.NewSingleHostReverseProxy(backend)
	var down, expired atomic.Bool
	var stopStatus atomic.Int32
	var refuseStop int32
	slow := os.Getenv("JESUSD_SLOW_PEER") == "1"
	draft := os.Getenv("JESUSD_DRAFT_PEER") == "1"
	var dropped, recovered bool
	tlsServer := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if down.Load() {
			panic(http.ErrAbortHandler)
		}
		if status := stopStatus.Load(); status != 0 && r.URL.Path == "/ws" {
			state, _ := a.peers.snapshot()
			if state.FileToken != "" && r.Header.Get("Authorization") == "Bearer "+state.FileToken {
				w.WriteHeader(int(status))
				return
			}
		}
		if expired.Load() && r.URL.Path == "/api/orchestration/shell" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		r.Host = "example.com"
		r.Header.Set("X-Forwarded-Proto", "https")
		r.Header.Set("X-Forwarded-Host", "example.com")
		proxy.ServeHTTP(w, r)
	}))
	defer tlsServer.Close()
	a.channels = make(peerChannels)
	relay := newService(anyone, a.call)
	relay.channels = a.channels
	listener, err := net.Listen("unix", "@reply-relay-"+secret()[:20])
	if err != nil {
		t.Fatal(err)
	}
	go relay.serve(listener)
	lease, releaseLease := context.WithCancel(context.Background())
	defer releaseLease()
	defer listener.Close()
	go relayForTest(lease, listener.Addr().String(), tlsServer.Listener.Addr().String())
	ca := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: tlsServer.Certificate().Raw})
	act := func(r peerRequest) []peerProject {
		t.Helper()
		ctx, cancel := context.WithTimeout(context.Background(), 55*time.Second)
		defer cancel()
		projects, err := a.configurePeer(ctx, r)
		if err != nil {
			t.Fatalf("action %s failed: %v; linked=%v authorized=%v", r.Action, err, a.peers.state.EnvironmentID != "", a.peers.state.Grant != "")
		}
		t.Log("ok", r.Action)
		return projects
	}
	projects := act(peerRequest{Action: "link", Approve: true, URL: "https://example.com", CA: string(ca), PairingCode: pairCode(t, b)})
	if len(projects) != 1 {
		t.Fatalf("got %d projects", len(projects))
	}
	env := a.peers.state.EnvironmentID
	if a.peers.state.mode() != fullAccess {
		t.Fatal("linked with less than the code allows")
	}
	act(peerRequest{Action: "select", EnvironmentID: env, ProjectID: projects[0].ID})
	s := newService(anyone, a.call)
	s.stream = a.streamReply
	dial := listen(t, s)
	send := func(r cardRequest, stop bool) map[string]any {
		t.Helper()
		c := dial()
		defer c.Close()
		c.SetDeadline(time.Now().Add(7 * time.Minute))
		if _, err := c.Write(cardLine(t, r)); err != nil {
			t.Fatal(err)
		}
		dec := json.NewDecoder(c)
		for {
			var m map[string]any
			if err := dec.Decode(&m); err != nil {
				t.Fatal(err)
			}
			text, _ := m["text"].(string)
			t.Logf("%v %v bytes=%d reason=%v", m["seq"], m["state"], len(text), m["reason"])
			if r.EnvironmentID != "local" && m["environmentId"] != env {
				t.Fatal("wrong machine")
			}
			// Interrupt after three streamed paragraphs, independently of the fixture wording.
			draftReady := draft && r.Text == "Draft a reply to this" && strings.Count(text, "\n\n") >= 3
			if !dropped && (slow && strings.Count(text, "LabPulse Studio ") >= 3 || draftReady) {
				dropped = true
				down.Store(true)
				tlsServer.CloseClientConnections()
				outage := 8 * time.Second
				if draft {
					outage = 13 * time.Second
				}
				time.AfterFunc(outage, func() { down.Store(false) })
			}
			if dropped && m["reason"] == "offline" {
				recovered = true
			}
			if terminalReply(m) {
				return m
			}
			if stop && len(text) > 0 {
				stopStatus.Store(refuseStop)
				io.WriteString(c, "{\"operation\":\"cancel\"}\n")
				stop = false
			}
		}
	}
	r := testCard()
	if draft {
		r.Text = "Introduce the project"
	}
	r.EnvironmentID = env
	r.RouteID = a.peers.state.RouteID
	r.ModelSelection = fixtureModel(t, a, r.RouteID)
	if slow {
		r.Text = "SlowStudio906"
	}
	started := time.Now()
	first := send(r, false)
	if slow && (!dropped || !recovered || time.Since(started) < 5*time.Minute || strings.Count(first["text"].(string), "LabPulse Studio ") != 33) {
		t.Fatal("incomplete remote stream after drop")
	}
	if first["state"] != "complete" || first["text"] == "" || first["promptId"] != r.MessageID {
		t.Fatal("remote launch failed")
	}
	// Reopen the persisted proxy and T3 server on a new runtime port.
	// The Android process only retained the original prompt UUID.
	restart := func() {
		t.Helper()
		a.stop()
		a.peers.route.close()
		a.peers = peerHub{}
		if guard := os.Getenv("JESUSD_PEER_GUARD"); guard != "" {
			if err := a.preparePeer(context.Background(), guard); err != nil || a.peers.route == nil {
				t.Fatal("valid route quarantined", err)
			}
		} else if err := a.restorePeer(); err != nil {
			t.Fatal(err)
		}
		if err := a.start(); err != nil {
			t.Fatal(err)
		}
		if err := a.ready(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	restart()
	reattach := cardRequest{EnvironmentID: env, ThreadID: first["threadId"].(string), MessageID: r.MessageID, Attach: true}
	a.peers.dispatch.Lock()
	snapshot := send(reattach, false)
	a.peers.dispatch.Unlock()
	if snapshot["turnId"] != first["turnId"] || snapshot["text"] != first["text"] {
		t.Fatal("attachment by original prompt lost")
	}
	replay := send(r, false)
	if replay["turnId"] != first["turnId"] || replay["threadId"] != first["threadId"] {
		t.Fatal("replayed launch changed target")
	}
	r.ThreadID = first["threadId"].(string)
	checkModel(t, b, r.ThreadID)
	checkAccess(t, b, r.ThreadID, "full-access", "mcp_elicitations/dangerFullAccess")
	r.ModelSelection = nil
	r.CommandID = "2a6b2022-2419-4ffc-8b83-110f673487f4"
	r.MessageID = "9bb14e4c-10f1-430f-8889-fcdd03bc786e"
	r.Text = "Describe the scene"
	follow := send(r, true)
	if follow["state"] != "interrupted" {
		t.Fatal("interrupt failed")
	}
	// Simulate a crash after the linked server accepted a follow-up but
	// before the phone saved the server's prompt and run IDs.
	a.peers.mu.Lock()
	persisted := a.peers.state
	persisted.Prompts = nil
	err = a.savePeer(persisted)
	a.peers.mu.Unlock()
	if err != nil {
		t.Fatal(err)
	}
	restart()
	lost := cardRequest{EnvironmentID: env, ThreadID: r.ThreadID, MessageID: r.MessageID, Attach: true}
	if got := send(lost, false); got["state"] != "failed" || got["accepted"] != nil {
		t.Fatal("missing mapping selected a run or claimed delivery")
	}
	// A surviving card still holds the original command. Replaying it
	// must find the interrupted run, not start a second provider turn.
	for _, request := range []cardRequest{r, lost} {
		got := send(request, false)
		if got["state"] != "interrupted" || got["turnId"] != follow["turnId"] || got["threadId"] != r.ThreadID {
			t.Fatal("follow-up replay or reattachment changed the run")
		}
	}
	act(peerRequest{Action: "attachments", EnvironmentID: env, PairingCode: pairCode(t, b)})
	r.Context = &replyContext{App: "Draft Box", Picture: testPicture(t)}
	r.CommandID = "f0cbd8fb-a10f-491e-9967-fd53865feb62"
	r.MessageID = "ce44c11e-78c5-4552-9775-dfa301a0f27f"
	if send(r, false)["state"] != "complete" {
		t.Fatal("attachment failed")
	}
	r.ThreadID = ""
	// Refuse creation after the phone has allocated a deterministic ID.
	// A corrected prompt must not be directed to a nonexistent thread.
	r.CommandID = "80af96ae-e34d-45dc-99b1-e6c02ee846fc"
	r.MessageID = "231c9be4-b6ee-41bf-9805-42bdb9463367"
	stopStatus.Store(http.StatusForbidden)
	rejected := send(r, false)
	stopStatus.Store(0)
	if rejected["accepted"] != false || rejected["threadId"] != "" {
		t.Fatal("refused thread creation left a destination")
	}
	stopStatus.Store(http.StatusServiceUnavailable)
	unknown := send(r, false)
	stopStatus.Store(0)
	if unknown["reason"] != "offline" || unknown["accepted"] != nil || unknown["threadId"] != "" {
		t.Fatal("ambiguous thread creation left a destination or allowed editing")
	}
	r.CommandID = "dbfc293a-b29c-497a-957c-d663890d75bc"
	r.MessageID = "b1670fb9-3a9e-4a24-98b2-775a4d681697"
	if draft {
		r.Text = "Draft a reply to this"
	}
	r.ModelSelection = fixtureModel(t, a, r.RouteID)
	began := time.Now()
	image := send(r, false)
	if draft {
		if !dropped || !recovered || time.Since(began) < 90*time.Second || !strings.HasSuffix(fmt.Sprint(image["text"]), "See you soon!") {
			t.Fatal("draft did not survive the outage")
		}
		t.Log("draft recovered after", time.Since(began))
		restart()
		replay := send(r, false)
		if replay["turnId"] != image["turnId"] || replay["threadId"] != image["threadId"] || replay["text"] != image["text"] {
			t.Fatal("draft replay changed the result")
		}
		r.Text = "Make it shorter"
	}
	if image["state"] != "complete" || image["threadId"] == first["threadId"] {
		t.Fatal("new image thread failed")
	}
	r.ThreadID = image["threadId"].(string)
	checkModel(t, b, r.ThreadID)
	checkAccess(t, b, r.ThreadID, "full-access")
	r.ModelSelection = nil
	// Treat the acknowledgement as lost. No turn ID is available to the
	// phone. Recover from the original message and deterministic thread ID.
	if snapshot := send(cardRequest{Attach: true, EnvironmentID: env, ThreadID: relatedID(r.CommandID, "remote-thread"), MessageID: r.MessageID}, false); snapshot["turnId"] != image["turnId"] || snapshot["text"] != image["text"] {
		t.Fatal("file reattach lost the original prompt")
	}
	r.Context = nil
	r.CommandID = "1e3c3b32-b870-43dc-96f1-87ad6d1512e7"
	r.MessageID = "d59a7da0-09a0-4e99-8bd4-d4f7367a3a2f"
	next := send(r, false)
	checkModel(t, b, r.ThreadID)
	if next["state"] != "complete" || next["threadId"] != image["threadId"] || next["turnId"] == image["turnId"] {
		t.Fatal("same-thread continuation after file dispatch failed")
	}
	if draft {
		if next["text"] != "Thanks, Maya! Thursday works." {
			t.Fatal("unexpected follow-up answer")
		}
		checkDraftTurns(t, b.home)
		r.Text = "Review the notes"
	}
	r.CommandID = "b4b44da4-f25d-4f01-a582-1802c9527dc1"
	r.MessageID = "c00bdcd8-288a-4bd1-aa4a-300e58e542c0"
	r.Context = &replyContext{File: &replyFile{"notes.txt", "text/plain", []byte("Book club Friday at 7")}}
	if file := send(r, false); file["state"] != "complete" || file["threadId"] != image["threadId"] {
		t.Fatal("text file failed")
	}
	r.Context = nil
	r.CommandID = "d4a30332-6199-4b84-817a-43573b1ae168"
	r.MessageID = "bed6e5f2-9235-46a1-a0d0-ccfb9d2c39ec"
	if send(r, true)["state"] != "interrupted" {
		t.Fatal("client interrupt failed")
	}
	// Revoke only the file client while a long reply is underway. The
	// link can still observe it but may never replace the client for Stop.
	r.CommandID = "ab2635bf-89fb-408d-abf7-c3de6a9cb933"
	r.MessageID = "0d57ebb0-f63f-48f5-b2df-412538c2831d"
	r.Text = "SlowStudio906"
	observe := cardRequest{Attach: true, EnvironmentID: env, ThreadID: r.ThreadID, MessageID: r.MessageID}
	checkStop := func(request cardRequest, status int32, keepToken bool) {
		t.Helper()
		refuseStop = status
		result := send(request, true)
		stopStatus.Store(0)
		state, _ := a.peers.snapshot()
		if result["reason"] != "stop_refused" || result["accepted"] != nil || (state.FileToken != "") != keepToken {
			t.Fatal("Stop did not respect file authority", status, result["state"], result["reason"])
		}
	}
	checkStop(r, http.StatusForbidden, true)
	checkStop(observe, http.StatusUnauthorized, false)
	checkStop(observe, 0, false)
	act(peerRequest{Action: "attachments", EnvironmentID: env, PairingCode: pairCode(t, b)})
	if send(observe, true)["state"] != "interrupted" {
		t.Fatal("Stop after re-pairing failed")
	}
	r.Text = "Review the notes"
	expired.Store(true)
	r.CommandID = "9d579b88-baf5-46a0-9869-99f836342860"
	r.MessageID = "18abff45-015c-4ec5-9832-eec021b6fe62"
	if failed := send(r, false); failed["accepted"] != false || a.peers.state.FileToken != "" {
		t.Fatal("expired session wasn't cleared")
	}
	expired.Store(false)
	if snapshot := send(cardRequest{Attach: true, EnvironmentID: env, ThreadID: r.ThreadID, TurnID: image["turnId"].(string)}, false); snapshot["text"] != image["text"] {
		t.Fatal("expired files prevented read-only restore")
	}
	if failed := send(r, false); failed["accepted"] != false {
		t.Fatal("file thread switched to the link")
	}
	act(peerRequest{Action: "attachments", EnvironmentID: env, PairingCode: pairCode(t, b)})
	grant := a.peers.state.Grant
	down.Store(true)
	failed, cancelUnlink := context.WithCancel(context.Background())
	cancelUnlink()
	if _, err := a.configurePeer(failed, peerRequest{Action: "unlink", EnvironmentID: env}); err == nil {
		t.Fatal("unlink succeeded without a server")
	}
	if !a.peers.state.Removing || a.peers.state.Grant != grant {
		t.Fatal("unlink discarded grant before revocation")
	}
	a.stop()
	a.peers.route.close()
	a.peers = peerHub{}
	if err := a.restorePeer(); err != nil {
		t.Fatalf("restart after failed unlink: %v", err)
	}
	if err := a.start(); err != nil {
		t.Fatal(err)
	}
	if err := a.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !a.peers.state.Removing || a.peers.state.Grant != grant || a.peers.route.lifetime.Err() == nil {
		t.Fatal("restart lost the pending revocation")
	}
	if failed := send(reattach, false); failed["state"] != "failed" || failed["accepted"] != nil {
		t.Fatal("failed attach made a submission claim")
	}
	if guard := os.Getenv("JESUSD_PEER_GUARD"); guard != "" {
		// Another process owns the saved port. Exercise startup, local use,
		// a refused peer request, and unlink while it records any connection.
		a.stop()
		addr := a.peers.route.addr
		a.peers.route.close()
		a.peers = peerHub{}
		trap, err := net.Listen("tcp4", addr)
		if err != nil {
			t.Fatal(err)
		}
		defer trap.Close()
		if err := a.preparePeer(context.Background(), guard); err != nil || a.peers.route != nil || a.peers.state.Grant != grant || !a.peers.state.Removing {
			t.Fatal("failed to quarantine occupied port", err)
		}
		if err := a.start(); err != nil {
			t.Fatal(err)
		}
		if err := a.ready(context.Background()); err != nil {
			t.Fatal(err)
		}
		if failed := send(reattach, false); failed["state"] != "failed" {
			t.Fatal("remote remained available")
		}
		local := testCard()
		local.Text = "Introduce the project" // testCard's own text starts the 99-second draft.
		if send(local, false)["state"] != "complete" {
			t.Fatal("local prompt unavailable")
		}
		defer func() {
			trap.(*net.TCPListener).SetDeadline(time.Now().Add(100 * time.Millisecond))
			if c, err := trap.Accept(); err == nil {
				c.Close()
				t.Fatal("traffic to occupied port")
			}
		}()
	}
	act(peerRequest{Action: "unlink", EnvironmentID: env})
	down.Store(false)
	api, release, err := a.replyAPI(context.Background(), "orchestration:read")
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	if _, err := api.bridge(context.Background(), grant); err == nil {
		t.Fatal("local agent grant remained active after unlink")
	}
	if send(r, false)["state"] != "failed" {
		t.Fatal("unlinked request allowed")
	}
	// A code without the scopes for full access still links, and a new chat there asks as before.
	a.peers.route.close()
	act(peerRequest{Action: "link", Approve: true, URL: "https://example.com", CA: string(ca), PairingCode: pairCode(t, b, "orchestration:read", "orchestration:operate")})
	act(peerRequest{Action: "select", EnvironmentID: env, ProjectID: projects[0].ID})
	if a.peers.state.mode() != peerAccess {
		t.Fatal("linked with more than the code allows")
	}
	limited := testCard()
	limited.Text = "Introduce the project"
	limited.EnvironmentID, limited.RouteID = env, a.peers.state.RouteID
	limited.CommandID = "6c0f9f8e-59c4-4a55-9a5c-2f8ad34f3a11"
	limited.MessageID = "0b8f5b06-62f3-41f1-8f4c-c83c0b0a0c11"
	last := send(limited, false)
	if last["state"] != "complete" || last["capped"] != true || first["capped"] != nil {
		t.Fatal("limited link", last["state"], last["capped"], first["capped"])
	}
	checkAccess(t, b, last["threadId"].(string), "approval-required")
	// T3 itself holds the link to its access. Nothing here can raise it.
	a.peers.state.Access = fullAccess
	limited.CommandID = "6c0f9f8e-59c4-4a55-9a5c-2f8ad34f3a12"
	limited.MessageID = "0b8f5b06-62f3-41f1-8f4c-c83c0b0a0c12"
	last = send(limited, false)
	if last["state"] != "complete" || last["capped"] != true || a.peers.state.mode() != peerAccess {
		t.Fatal("link above its access", last["state"], last["reason"], last["capped"])
	}
	checkAccess(t, b, last["threadId"].(string), "approval-required")
	act(peerRequest{Action: "unlink", EnvironmentID: env})
}

// Simulate the Android lease. TLS still terminates in the test daemon, and
// all sockets are inside the isolated namespace.
func relayForTest(ctx context.Context, service, destination string) {
	for ctx.Err() == nil {
		c, err := net.Dial("unix", service)
		if err != nil {
			return
		}
		stop := context.AfterFunc(ctx, func() { c.Close() })
		if _, err = io.WriteString(c, "{\"operation\":\"peerChannel\",\"address\":\"example.com:443\"}\n"); err != nil {
			stop()
			c.Close()
			return
		}
		var start [1]byte
		if _, err := io.ReadFull(c, start[:]); err != nil {
			stop()
			c.Close()
			continue
		}
		if start[0] != 1 {
			stop()
			c.Close()
			return
		}
		target, err := net.Dial("tcp", destination)
		if err != nil {
			stop()
			c.Close()
			return
		}
		if _, err = c.Write([]byte{1}); err != nil {
			stop()
			c.Close()
			target.Close()
			continue
		}
		go func() {
			defer stop()
			defer c.Close()
			defer target.Close()
			go func() { io.Copy(target, c); target.Close() }()
			io.Copy(c, target)
		}()
	}
}

func TestPeerRevokeChecksStatus(t *testing.T) {
	for _, code := range []int{204, 403, 500} {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path != "/oauth/mcp/revoke" || r.Method != "POST" || r.FormValue("token") != "fixture" || r.Header.Get("Authorization") != "" {
				t.Error("unexpected revoke request")
			}
			w.WriteHeader(code)
		}))
		api := replyAPI{client: server.Client(), origin: server.URL}
		err := api.revokeBridge(context.Background(), "fixture")
		server.Close()
		if (err == nil) != (code == 204) {
			t.Fatalf("revoke status %d returned %v", code, err)
		}
	}
}

func TestPeerUnlinkCancelsSettings(t *testing.T) {
	d := &daemon{base: t.TempDir()}
	life, shutdown := context.WithCancel(context.Background())
	defer shutdown()
	d.peers.state = peerState{EnvironmentID: "studio", Grant: "fixture"}
	d.peers.route = &peerRoute{lifetime: life, cancel: shutdown}
	// Model a listing blocked in a network read. Release it only when
	// configurePeer cancels that context, as the transport does.
	stalled, interrupt := context.WithCancel(context.Background())
	defer interrupt()
	d.peers.settings.Lock()
	d.peers.cancelSettings = interrupt
	done := make(chan struct{})
	go func() {
		defer close(done)
		<-stalled.Done()
		d.peers.mu.Lock()
		d.peers.cancelSettings = nil
		d.peers.settings.Unlock()
		d.peers.mu.Unlock()
	}()
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if _, err := d.configurePeer(ctx, peerRequest{Action: "unlink", EnvironmentID: "other"}); err == nil || stalled.Err() != nil {
		t.Fatal("wrong environment interrupted settings")
	}
	if _, err := d.configurePeer(ctx, peerRequest{Action: "unlink", EnvironmentID: "studio"}); err == nil {
		t.Fatal("confirmed revocation without T3")
	}
	select {
	case <-done:
	case <-ctx.Done():
		t.Fatal("unlink left a pending listing")
	}
	if !d.peers.state.Removing || d.peers.state.Grant != "fixture" || life.Err() == nil {
		t.Fatal("route active or grant lost after interrupted unlink")
	}
}

// Inspect synthetic provider receipts separately from T3's replayed response.
// No message contents, pairing codes or image bytes are recorded.
func checkDraftTurns(t *testing.T, home string) {
	t.Helper()
	file, err := os.Open(filepath.Join(home, ".codex/fixture/turns.jsonl"))
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	dec := json.NewDecoder(file)
	var thread string
	var turns int
	for {
		var row struct {
			Thread                     string
			Turn                       int
			Draft, Image, App, Shorter bool
		}
		if err := dec.Decode(&row); err == io.EOF {
			break
		} else if err != nil {
			t.Fatal(err)
		}
		if !row.Draft && !row.Shorter && row.Thread != thread {
			continue
		}
		turns++
		switch turns {
		case 1:
			if !row.Draft || row.Shorter || !row.Image || !row.App || row.Thread == "" || row.Turn != 1 {
				t.Fatal("draft context missing")
			}
			thread = row.Thread
		case 2:
			if !row.Shorter || row.Draft || row.Image || row.Thread != thread || row.Turn != 2 {
				t.Fatal("wrong follow-up")
			}
		default:
			t.Fatal("duplicate provider turn")
		}
	}
	if turns != 2 {
		t.Fatalf("expected two provider turns, got %d", turns)
	}
	t.Log("app and image delivered once, continuation in same provider thread")
}

func TestPeerRecovery(t *testing.T) {
	for _, data := range []string{"{", `{"EnvironmentID":"studio","Origin":"http://invalid","Address":"127.0.0.1:4000","FileToken":"discard","Grant":"pending"}`} {
		d := &daemon{}
		if err := d.prepare(scratch(t)); err != nil {
			t.Fatal(err)
		}
		if err := publish(filepath.Join(d.base, "reply-link.json"), []byte(data)); err != nil {
			t.Fatal(err)
		}
		if err := d.preparePeer(context.Background(), "/missing"); err != nil || d.peers.route != nil {
			t.Fatal("no link database, local startup should be safe")
		}
		if d.peers.state.FileToken != "" || data != "{" && (!d.peers.state.Removing || d.peers.state.Grant != "pending") {
			t.Fatal("unsafe recovery state")
		}
		if _, err := d.configurePeer(context.Background(), peerRequest{Action: "projects"}); err == nil {
			t.Fatal("unverified route available")
		}
		if err := publish(filepath.Join(d.base, "userdata", "statev2.sqlite"), []byte("fixture")); err != nil {
			t.Fatal(err)
		}
		if err := d.preparePeer(context.Background(), "/missing"); err == nil {
			t.Fatal("could not check database, startup must fail closed")
		}
		guard := script(t, "echo studio")
		if err := d.preparePeer(context.Background(), guard); err != nil {
			t.Fatal(err)
		}
		if d.peers.state.EnvironmentID != "studio" || !d.peers.state.Removing {
			t.Fatal("lost disconnect target")
		}
	}
}
