package main

import (
	"context"
	"encoding/json"
	"slices"
	"testing"
)

func TestQuickIntent(t *testing.T) {
	r := testCard()
	r.QuickTitle = "Make this friendlier"
	if _, ok := parseReply(cardLine(t, r)); !ok {
		t.Fatal("new request")
	}
	for _, bad := range []func(*cardRequest){
		func(c *cardRequest) { c.ThreadID = "already-open" },
		func(c *cardRequest) { c.EnvironmentID = "remote" },
		func(c *cardRequest) { c.RouteID = "project" },
		func(c *cardRequest) { c.QuickTitle = "   " },
		func(c *cardRequest) { c.QuickTitle = "q\nx" },
	} {
		c := r
		bad(&c)
		if _, ok := parseReply(cardLine(t, c)); ok {
			t.Fatal("unsafe classification")
		}
	}
}
func TestQuickMembership(t *testing.T) {
	th := quickThread{ID: "a", ProjectID: "p", Status: "completed"}
	if th.eligible("p") {
		t.Fatal("not explicitly tagged")
	}
	th.Tags = []string{"personal", quickTag}
	if !th.eligible("p") || th.eligible("other") || !th.finished() {
		t.Fatal("membership")
	}
	active := "active"
	th.ActiveRunID = &active
	if th.finished() {
		t.Fatal("active")
	}
	th.ActiveRunID = nil
	th.PendingRuntimeRequest = "approval"
	if th.finished() {
		t.Fatal("waiting")
	}
	th.Lineage.RelationshipToParent = "subagent"
	if th.eligible("p") {
		t.Fatal("child")
	}
}
func TestQuickRealServer(t *testing.T) {
	d := &daemon{t3: loopbackOnly(t, "JESUSD_T3"), bridge: loopbackOnly(t, "JESUSD_BRIDGE")}
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	must(d.prepare(scratch(t)))
	must(d.start())
	defer d.stop()
	ctx := context.Background()
	must(d.ready(ctx))
	api, release, err := d.replyAPI(ctx, "orchestration:read", "orchestration:operate")
	must(err)
	defer release()
	target := replyTarget{api: api}
	first := testCard()
	first.QuickTitle = "Make this friendlier"
	create := first
	must(target.prepare(ctx, &create, d.work))
	normal := testCard()
	normal.CommandID = relatedID(normal.CommandID, "normal")
	must(target.prepare(ctx, &normal, d.work))
	history := func(want int) {
		t.Helper()
		var result struct {
			Chats []struct{ ThreadID, Title string }
		}
		must(json.Unmarshal(d.quick(ctx, ""), &result))
		if result.Chats == nil || len(result.Chats) != want || want == 1 && (result.Chats[0].ThreadID != create.ThreadID || result.Chats[0].Title != first.QuickTitle) {
			t.Fatalf("unexpected history %+v", result)
		}
	}
	history(1)
	must(api.dispatch(ctx, map[string]any{"type": "thread.tag.set", "commandId": relatedID(first.CommandID, "other"), "threadId": create.ThreadID, "tag": "personal", "tagged": true}))
	history(1)
	if string(d.quick(ctx, normal.ThreadID)) != string(failure(errThread)) {
		t.Fatal("promoted normal thread")
	}
	if string(d.quick(ctx, create.ThreadID)) != "{\"promoted\":true}\n" {
		t.Fatal("promotion")
	}
	history(0)
	must(target.prepare(ctx, &first, d.work))
	history(0)
	if first.ThreadID != create.ThreadID {
		t.Fatal("replayed in a new thread")
	}
	var sh struct{ Threads []quickThread }
	must(api.get(ctx, "/api/orchestration/shell", &sh))
	if len(sh.Threads) != 2 {
		t.Fatal("cloned thread")
	}
	for _, th := range sh.Threads {
		if th.ID == create.ThreadID && !slices.Equal(th.Tags, []string{"personal"}) {
			t.Fatal("promotion changed unrelated tags")
		}
	}
}
