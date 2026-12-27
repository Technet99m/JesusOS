package main

import (
	"bytes"
	"context"
	"encoding/json"
	"strings"
	"testing"
)

func TestProviderEnvelope(t *testing.T) {
	for _, tc := range []struct{ line, want string }{
		{`{"operation":"login"}`, "login"},
		{`{"operation":"login","threadId":"extra"}`, ""},
		{`{"operation":"login","operation":"login"}`, ""},
		{`{"operation":"vision","frame":"AQ=="}`, ""},
		{`{"operation":"vision","question":"?","frame":"?"}`, ""},
		{`{"operation":"list","frame":"AA=="}`, ""},
		{`{"operation":"new","title":"` + strings.Repeat("x", maxRequest) + `"}`, ""},
	} {
		op, _, ok := readRequest(strings.NewReader(tc.line + "\n"))
		if op != tc.want || ok != (tc.want != "") {
			t.Errorf("wrong operation %q or acceptance %t", op, ok)
		}
	}
	for _, size := range []int{300 * 1024, 300*1024 + 1} {
		buf, _ := json.Marshal(map[string]any{"operation": "vision", "question": "What's visible?", "frame": make([]byte, size)})
		op, _, ok := readRequest(bytes.NewReader(append(buf, '\n')))
		if ok != (size == 300*1024) || ok && op != "vision" {
			t.Error("frame length guard")
		}
		if _, problem := cameraAnswer(context.Background(), buf); problem != "invalid" {
			t.Error("invalid JPEG was accepted")
		}
	}
}
