package main

import (
	"encoding/json"
	"fmt"
	"os"
	"testing"
)

// TestRoute is built into jesusd's own tests by device-actions.test.ts. It passes T3's rows of one run
// through the real projection and prints the calls that the chat gets.
func TestRoute(t *testing.T) {
	var rows []obj
	if err := json.NewDecoder(os.Stdin).Decode(&rows); err != nil {
		t.Fatal(err)
	}
	p := started(t)
	var out map[string]any
	for i, row := range rows {
		id := fmt.Sprint("tool", i)
		out = mustApply(t, p, event(4+i, "turn-item.updated", itemRow(id, "R", "dynamic_tool", "running", 4+i, row)))
	}
	calls, _ := out["phoneCalls"].([]string)
	raw, _ := json.Marshal(calls)
	fmt.Printf("calls %s\n", raw)
}
