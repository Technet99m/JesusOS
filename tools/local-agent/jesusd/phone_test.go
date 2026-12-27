package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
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

func TestTaskClientsRejectInteractiveTools(t *testing.T) {
	for _, manual := range []bool{false, true} {
		for name, args := range map[string]string{"phone_apps": "{}", "phone_start": `{"task":"Open Contacts"}`} {
			var out bytes.Buffer
			c := phoneClient{manual: manual, out: json.NewEncoder(&out), in: bufio.NewReader(strings.NewReader(""))}
			if _, err := c.call(t.Context(), name, json.RawMessage(args)); err == nil || out.Len() != 0 {
				t.Errorf("manual %v: forwarded %s outside interactive mode", manual, name)
			}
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

func TestPhoneModes(t *testing.T) {
	for operation, want := range map[string]struct {
		manual bool
		model  any
		state  string // of errPhoneDeclined, which only manualResult tells apart
	}{
		"phone":  {false, phoneModel, "unavailable"},
		"manual": {true, generalPhoneModel, "unsupported"},
	} {
		mode, ok := modeFor(operation)
		if !ok || mode.manual != want.manual || reflect.ValueOf(mode.model).Pointer() != reflect.ValueOf(want.model).Pointer() || mode.result(errPhoneDeclined) != want.state {
			t.Errorf("wrong mode for %s", operation)
		}
	}
	if mode, ok := modeFor("preflight"); !ok || mode.manual || mode.model != nil {
		t.Error("preflight must not have a model")
	}
	const grant = "10579cda-fd07-4905-adf4-9be482684836"
	for _, operation := range []string{"", "Manual", "general", "login"} {
		if _, ok := modeFor(operation); ok || withController(context.Background(), grant, operation) != "invalid" {
			t.Errorf("accepted %q", operation)
		}
	}
	// Preflight is not a task that the app may start.
	if runPhoneTask(context.Background(), grant, "preflight") != "invalid" || runPhoneTask(context.Background(), "bad", "manual") != "invalid" {
		t.Error("accepted a wrong task")
	}
}

func TestPhoneResults(t *testing.T) {
	private := errors.New(phoneSecret)
	for _, c := range []struct {
		err           error
		phone, manual string
	}{
		{nil, "finished", "finished"},
		{errPhoneSignedOut, "signed_out", "signed_out"},
		{errPhoneTimeout, "unavailable", "timeout"},
		{errPhoneLimit, "unavailable", "timeout"},
		{context.DeadlineExceeded, "unavailable", "timeout"},
		{errPhoneDeclined, "unavailable", "unsupported"},
		{errPhoneRefused, "unavailable", "unsupported"},
		{errPhoneScreen, "unavailable", "unsupported"},
		{errPhoneTool, "unavailable", "unavailable"},
		{errPhoneNoTask, "unavailable", "unavailable"},
		{errPhoneOffline, "unavailable", "unavailable"},
		{errPhoneFailed, "unavailable", "failed"},
		{errPhoneStopped, "unavailable", "failed"},
		{errPhoneEnded, "unavailable", "failed"},
		{context.Canceled, "unavailable", "failed"},
		{private, "unavailable", "failed"},
	} {
		if got := phoneResult(c.err); got != c.phone {
			t.Errorf("phone, %v: %s", c.err, got)
		}
		if got := manualResult(c.err); got != c.manual {
			t.Errorf("manual, %v: %s", c.err, got)
		}
	}
}

func TestPhoneActions(t *testing.T) {
	const id = `"id":"00000000-0000-4000-8000-000000000001",`
	for _, c := range []struct {
		fields        string
		phone, manual bool
	}{
		{`"action":"launch","app":"com.android.settings"`, true, false},
		{`"action":"launch","app":"com.example.people"`, false, true},
		{`"action":"launch","app":"not an app"`, false, false},
		{`"action":"launch"`, false, false},
		{`"action":"tap","node":0`, true, true},
		{`"action":"scrollUp","node":3`, true, true},
		{`"action":"scrollDown","node":3`, true, true},
		{`"action":"tap"`, false, false},
		{`"action":"tap","node":-1`, false, false},
		{`"action":"tap","node":"0"`, false, false},
		{`"action":"tap","node":0,"text":"x"`, false, false},
		{`"action":"tap","node":0,"x":500`, false, false},
		{`"action":"type","node":1,"text":"Ada"`, false, true},
		{`"action":"type","node":1`, false, false},
		{`"action":"type","text":"Ada"`, false, false},
		{`"action":"type","node":1,"text":" "`, false, false},
		{`"action":"back"`, false, true},
		{`"action":"done","evidence":"Dark theme"`, true, true},
		{`"action":"done","evidence":"Ada"`, false, true},
		{`"action":"done","evidence":""`, false, false},
		{`"action":"done"`, false, false},
		{`"action":"stop"`, true, true},
		{`"action":"home"`, false, false},
		{`"action":"longPress","node":1`, false, false},
		{`"action":"swipe"`, false, false},
	} {
		for _, manual := range []bool{false, true} {
			want := c.phone
			if manual {
				want = c.manual
			}
			for prefix, want := range map[string]bool{id: want, "": false, `"id":"x",`: false} {
				var out bytes.Buffer
				in := strings.NewReader(`{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"{\"state\":\"working\"}"}]}}` + "\n")
				client := phoneClient{out: json.NewEncoder(&out), in: bufio.NewReader(in), manual: manual}
				_, err := client.call(context.Background(), "phone_act", json.RawMessage("{"+prefix+c.fields+"}"))
				if (err == nil) != want || (out.Len() != 0) != want {
					t.Errorf("manual %v, %s%s: %v", manual, prefix, c.fields, err)
				}
			}
		}
	}
}

func TestManualResponse(t *testing.T) {
	text := func(s string) string { b, _ := json.Marshal(s); return fmt.Sprintf(`{"type":"text","text":%s}`, b) }
	const image = `{"type":"image","data":"x"},`
	good := text(`{"apps":{"com.example.people":"People"},"task":"Add Ada"}`)
	for content, want := range map[string]bool{
		good:                 true,
		image + good:         true,
		good + "," + good:    false,
		image + image + good: false,
		text(`{"apps":{"com.android.settings":"Settings","a.b":"B"},"task":"Add Ada"}`): false,
		text(`{"apps":{"a.b":"B"},"task":"Turn on dark theme"}`):                        false,
		text(`{"apps":{"a.b":"B"},"task":""}`):                                          false,
		text(`{"apps":{},"task":"Add Ada"}`):                                            false,
	} {
		var out bytes.Buffer
		in := strings.NewReader(`{"jsonrpc":"2.0","id":1,"result":{"content":[` + content + "]}}\n")
		c := phoneClient{out: json.NewEncoder(&out), in: bufio.NewReader(in), manual: true}
		if _, err := c.call(context.Background(), "phone_observe", json.RawMessage("{}")); (err == nil) != want {
			t.Errorf("%s: %v", content, err)
		}
	}
}
