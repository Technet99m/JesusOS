package main

import (
	"encoding/json"
	"testing"
)

func TestSeedQuickChats(t *testing.T) {
	for _, initial := range []string{
		`{}`,
		`{"custom":{"keep":true},"defaultRuntimeMode":"full-access"}`,
	} {
		var values map[string]json.RawMessage
		if err := json.Unmarshal([]byte(initial), &values); err != nil {
			t.Fatal(err)
		}
		if !seedQuickChats(values) || seedQuickChats(values) {
			t.Fatal("expected exactly one change")
		}
		if string(values["hiddenThreadTags"]) != `["jesusos-quick-chat"]` || string(values["hideTaggedThreads"]) != "true" {
			t.Fatalf("wrong defaults: %s", values)
		}
		delete(values, "hiddenThreadTags")
		delete(values, "hideTaggedThreads")
		if got, err := json.Marshal(values); err != nil || string(got) != initial {
			t.Fatalf("other settings changed: %s, %v", got, err)
		}
	}
}

func TestSeedQuickChatsPreservesChoices(t *testing.T) {
	for _, saved := range []string{
		`{"hideTaggedThreads":false}`,
		`{"hideTaggedThreads":true}`,
		`{"hiddenThreadTags":[]}`,
		`{"hiddenThreadTags":["work"]}`,
		`{"hiddenThreadTags":["work"],"hideTaggedThreads":false}`,
		`{"hiddenThreadTags":["jesusos-quick-chat"],"hideTaggedThreads":false}`,
		`{"hiddenThreadTags":null}`,
	} {
		var values map[string]json.RawMessage
		if err := json.Unmarshal([]byte(saved), &values); err != nil {
			t.Fatal(err)
		}
		if seedQuickChats(values) {
			t.Errorf("reseeded %s", saved)
		}
		if got, err := json.Marshal(values); err != nil || string(got) != saved {
			t.Errorf("changed %s to %s, %v", saved, got, err)
		}
	}
}

func TestExtendActiveFilterOnce(t *testing.T) {
	values := map[string]json.RawMessage{
		"hideTaggedThreads": json.RawMessage("true"),
		"hiddenThreadTags":  json.RawMessage(`["work","other"]`),
	}
	if !seedQuickChats(values) || seedQuickChats(values) || string(values["hiddenThreadTags"]) != `["work","other","jesusos-quick-chat"]` {
		t.Fatalf("unexpected filter %s", values)
	}
}
