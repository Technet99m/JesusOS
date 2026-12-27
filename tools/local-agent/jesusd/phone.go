package main

import (
	"bufio"
	"context"
	"encoding/json"
	"os/exec"
	"regexp"
	"runtime"
	"syscall"
	"time"
)

const errPhone stage = "phone task unavailable"

var taskID = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)

// The activity has already obtained an acceptance from the controller. There
// is no general-purpose command or method entry point on the Android socket.
// Only the locally generated UUID crosses this boundary.
func runPhoneTask(parent context.Context, id, operation string) string {
	if !taskID.MatchString(id) || (operation != "phone" && operation != "manual") {
		return "invalid"
	}
	ctx, cancel := context.WithTimeout(parent, 290*time.Second)
	defer cancel()
	return withController(ctx, id, operation)
}

func withController(ctx context.Context, id, operation string) string {
	if operation != "preflight" && !signedIn(ctx) {
		return "signed_out"
	}
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	cmd := exec.CommandContext(ctx, binDir+"/phone-mcp", "--android", "--task", id)
	cmd.Dir = binDir
	cmd.Env = []string{"PATH=/nonexistent"}
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	input, err := cmd.StdinPipe()
	if err != nil {
		return "unavailable"
	}
	output, err := cmd.StdoutPipe()
	if err != nil || cmd.Start() != nil {
		return "unavailable"
	}
	defer func() { input.Close(); cmd.Process.Kill(); cmd.Wait() }()
	// General observations can include a base64 window image. Only the
	// interactive T3 client uses pixels. The manual model sees semantic nodes.
	size := 512 << 10
	if operation == "manual" {
		size = 11 << 20
	}
	c := phoneClient{out: json.NewEncoder(input), in: bufio.NewReaderSize(output, size), manual: operation == "manual"}
	if c.init() != nil {
		return "unavailable"
	}
	if operation == "preflight" {
		state, err := c.call(ctx, "phone_status", json.RawMessage("{}"))
		if err == nil && string(state) == `{"state":"stale"}` {
			return "verified"
		}
		return "unavailable"
	}
	if c.manual {
		return manualResult(generalPhoneModel(ctx, c.call))
	}
	if err := phoneModel(ctx, c.call); err != nil {
		if err == errPhoneSignedOut {
			return "signed_out"
		}
		return "unavailable"
	}
	return "finished"
}

// Never return a provider or screen error verbatim to the app.
func manualResult(err error) string {
	switch err {
	case nil:
		return "finished"
	case errPhoneSignedOut:
		return "signed_out"
	case errPhoneTimeout, errPhoneLimit, context.DeadlineExceeded:
		return "timeout"
	case errPhoneDeclined, errPhoneRefused, errPhoneScreen:
		return "unsupported"
	case errPhoneTool, errPhoneNoTask, errPhoneOffline:
		return "unavailable"
	default:
		return "failed"
	}
}

type phoneClient struct {
	manual bool
	in     *bufio.Reader
	out    *json.Encoder
	seq    int
}

func (c *phoneClient) request(method string, params any, dst any) error {
	c.seq++
	if c.seq > 64 || c.out.Encode(map[string]any{"jsonrpc": "2.0", "id": c.seq, "method": method, "params": params}) != nil {
		return errPhone
	}
	data, err := c.in.ReadSlice('\n')
	var response struct {
		JSONRPC       string
		ID            int
		Error, Result json.RawMessage
	}
	if err != nil || json.Unmarshal(data, &response) != nil || response.JSONRPC != "2.0" || response.ID != c.seq || response.Error != nil || json.Unmarshal(response.Result, dst) != nil {
		return errPhone
	}
	return nil
}
func (c *phoneClient) init() error {
	var info struct {
		ServerInfo      struct{ Name string }
		ProtocolVersion string
	}
	const version = "2025-11-25"
	if c.request("initialize", map[string]any{"protocolVersion": version, "capabilities": struct{}{}, "clientInfo": map[string]string{"name": "phone", "version": "1"}}, &info) != nil ||
		info.ServerInfo.Name != "phone-use" || info.ProtocolVersion != version {
		return errPhone
	}
	return c.out.Encode(map[string]any{"jsonrpc": "2.0", "method": "notifications/initialized"})
}
func (c *phoneClient) call(ctx context.Context, name string, args json.RawMessage) (json.RawMessage, error) {
	if ctx.Err() != nil || len(args) > 4096 || !json.Valid(args) {
		return nil, errPhone
	}
	switch name {
	case "phone_observe", "phone_status":
	case "phone_act":
		var a struct{ Action, App, Evidence string }
		if json.Unmarshal(args, &a) != nil {
			return nil, errPhone
		}
		switch a.Action {
		case "launch":
			if a.App == "" || (a.App == phoneApp) == c.manual {
				return nil, errPhone
			}
		case "done":
			if !c.manual && a.Evidence != phoneLabel {
				return nil, errPhone
			}
		case "type", "back":
			if !c.manual {
				return nil, errPhone
			}
		case "tap", "scrollUp", "scrollDown", "stop":
		default:
			return nil, errPhone
		}
	default:
		return nil, errPhone
	}
	var result struct {
		IsError bool
		Content []struct{ Type, Text string }
	}
	if c.request("tools/call", map[string]any{"name": name, "arguments": args}, &result) != nil || result.IsError || ctx.Err() != nil {
		return nil, errPhone
	}
	content := result.Content
	if c.manual && len(content) == 2 && content[0].Type == "image" {
		content = content[1:]
	}
	if len(content) != 1 || content[0].Type != "text" {
		return nil, errPhone
	}
	data := json.RawMessage(content[0].Text)
	var observation struct {
		State, Task string
		Apps        map[string]string
	}
	if json.Unmarshal(data, &observation) != nil {
		return nil, errPhone
	}
	if observation.State == "" {
		if c.manual {
			if _, settings := observation.Apps[phoneApp]; settings || observation.Task == "" || observation.Task == phoneTask || len(observation.Apps) == 0 {
				return nil, errPhone
			}
		} else if observation.Task != phoneTask || len(observation.Apps) != 1 || observation.Apps[phoneApp] != "Settings" {
			return nil, errPhone
		}
	} else {
		// Never forward other fields from a status message to the model.
		return json.Marshal(map[string]string{"state": observation.State})
	}
	return data, nil
}
