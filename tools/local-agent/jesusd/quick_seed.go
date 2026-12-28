package main

import (
	"encoding/json"
	"slices"
)

const quickTag = "jesusos-quick-chat"

// Supply a local default once. Extend an active filter, never turn a saved
// filter back on: it could hide unrelated project work.
func seedQuickChats(values map[string]json.RawMessage) bool {
	toggle, configured := values["hideTaggedThreads"]
	list, saved := values["hiddenThreadTags"]
	if !configured && !saved {
		values["hiddenThreadTags"] = json.RawMessage(`["` + quickTag + `"]`)
		values["hideTaggedThreads"] = json.RawMessage(`true`)
		return true
	}
	var tags []string
	if string(toggle) != "true" || json.Unmarshal(list, &tags) != nil || len(tags) == 0 || slices.Contains(tags, quickTag) {
		return false
	}
	values["hiddenThreadTags"], _ = json.Marshal(append(tags, quickTag))
	return true
}
