package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"strings"
	"testing"
)

func TestPhoneBoundary(t *testing.T) {
	const grant = "10579cda-fd07-4905-adf4-9be482684836"
	for _, id := range []string{"", "bad", strings.ToUpper(grant), grant + "x", grant} {
		line, _ := json.Marshal(map[string]string{"operation": "phone", "threadId": id})
		_, _, ok := readRequest(bytes.NewReader(append(line, '\n')))
		if ok != (id == grant) {
			t.Error("unexpected grant validation")
		}
	}
	for _, tc := range []struct{ method, args string }{
		{"run", "{}"}, {"phone_act", `{"action":"launch","app":"other"}`},
		{"phone_act", `{"action":"tapAt"}`}, {"phone_act", `{"action":"done","evidence":"other"}`},
	} {
		var out bytes.Buffer
		c := phoneClient{out: json.NewEncoder(&out), in: bufio.NewReader(strings.NewReader(""))}
		if _, err := c.call(context.Background(), tc.method, json.RawMessage(tc.args)); err == nil || out.Len() != 0 {
			t.Error("unsafe action reached the transport")
		}
	}
}
func TestPhoneResponse(t *testing.T) {
	for _, tc := range []struct {
		msg string
		ok  bool
	}{
		{`{"state":"queued","extra":"private"}`, true},
		{`{"apps":{"com.android.settings":"Settings"},"task":"Turn on dark theme"}`, true},
		{`{"apps":{"other":"Settings"},"task":"Turn on dark theme"}`, false},
		{`{"apps":{"com.android.settings":"Settings"},"task":"other"}`, false},
	} {
		var in, out bytes.Buffer
		json.NewEncoder(&in).Encode(map[string]any{"id": 1, "jsonrpc": "2.0", "result": map[string]any{"content": []any{map[string]string{"type": "text", "text": tc.msg}}}})
		c := phoneClient{out: json.NewEncoder(&out), in: bufio.NewReader(&in)}
		result, err := c.call(context.Background(), "phone_observe", json.RawMessage("{}"))
		if (err == nil) != tc.ok || bytes.Contains(result, []byte("private")) {
			t.Error("bad tool response handling")
		}
	}
}
