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
func pairCode(t *testing.T, d *daemon) string {
	t.Helper()
	c := exec.Command(d.t3, "auth", "pairing", "create", "--base-dir", d.base, "--ttl", "5m", "--label", "Fixture", "--json")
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
	var down atomic.Bool
	slow := os.Getenv("JESUSD_SLOW_PEER") == "1"
	var dropped, recovered bool
	tlsServer := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if down.Load() {
			panic(http.ErrAbortHandler)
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
			if m["environmentId"] != env {
				t.Fatal("wrong machine")
			}
			if slow && !dropped && strings.Count(text, "LabPulse Studio ") >= 3 {
				dropped = true
				down.Store(true)
				tlsServer.CloseClientConnections()
				time.AfterFunc(8*time.Second, func() { down.Store(false) })
			}
			if dropped && m["reason"] == "offline" {
				recovered = true
			}
			if terminalReply(m) {
				return m
			}
			if stop && len(text) > 0 {
				io.WriteString(c, "{\"operation\":\"cancel\"}\n")
				stop = false
			}
		}
	}
	r := testCard()
	r.EnvironmentID = env
	r.RouteID = a.peers.state.RouteID
	if slow {
		r.Text = "SlowStudio906"
	}
	started := time.Now()
	first := send(r, false)
	if slow && (!dropped || !recovered || time.Since(started) < 5*time.Minute || strings.Count(first["text"].(string), "LabPulse Studio ") != 33) {
		t.Fatal("incomplete remote stream after drop")
	}
	if first["state"] != "complete" || first["text"] == "" {
		t.Fatal("remote launch failed")
	}
	// Reopen the persisted proxy and T3 server on a new runtime port.
	// The Android process only retained the original prompt UUID.
	a.stop()
	a.peers.route.close()
	a.peers = peerHub{}
	if err := a.restorePeer(); err != nil {
		t.Fatal(err)
	}
	if err := a.start(); err != nil {
		t.Fatal(err)
	}
	if err := a.ready(context.Background()); err != nil {
		t.Fatal(err)
	}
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
	r.CommandID = "2a6b2022-2419-4ffc-8b83-110f673487f4"
	r.MessageID = "9bb14e4c-10f1-430f-8889-fcdd03bc786e"
	r.Text = "Make it shorter"
	if send(r, true)["state"] != "interrupted" {
		t.Fatal("interrupt failed")
	}
	act(peerRequest{Action: "attachments", EnvironmentID: env, PairingCode: pairCode(t, b)})
	r.Context = &replyContext{App: "Draft Box", Picture: testPicture(t)}
	r.CommandID = "f0cbd8fb-a10f-491e-9967-fd53865feb62"
	r.MessageID = "ce44c11e-78c5-4552-9775-dfa301a0f27f"
	if send(r, false)["state"] != "complete" {
		t.Fatal("attachment failed")
	}
	r.ThreadID = ""
	r.CommandID = "dbfc293a-b29c-497a-957c-d663890d75bc"
	r.MessageID = "b1670fb9-3a9e-4a24-98b2-775a4d681697"
	image := send(r, false)
	if image["state"] != "complete" || image["threadId"] == first["threadId"] {
		t.Fatal("new image thread failed")
	}
	r.ThreadID = image["threadId"].(string)
	// Treat the acknowledgement as lost. No turn ID is available to the
	// phone. Recover from the original message and deterministic thread ID.
	if snapshot := send(cardRequest{Attach: true, EnvironmentID: env, ThreadID: relatedID(r.CommandID, "remote-thread"), MessageID: r.MessageID}, false); snapshot["turnId"] != image["turnId"] || snapshot["text"] != image["text"] {
		t.Fatal("file reattach lost the original prompt")
	}
	r.Context = nil
	r.CommandID = "1e3c3b32-b870-43dc-96f1-87ad6d1512e7"
	r.MessageID = "d59a7da0-09a0-4e99-8bd4-d4f7367a3a2f"
	if next := send(r, false); next["state"] != "complete" || next["threadId"] != image["threadId"] || next["turnId"] == image["turnId"] {
		t.Fatal("same-thread continuation after file dispatch failed")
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
