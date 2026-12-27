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
func runPhoneTask(parent context.Context, id string) string {
	if !taskID.MatchString(id) {
		return "invalid"
	}
	ctx, cancel := context.WithTimeout(parent, 290*time.Second)
	defer cancel()
	return withController(ctx, id, false)
}

func withController(ctx context.Context, id string, probe bool) string {
	if !probe && !signedIn(ctx) {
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
	c := phoneClient{out: json.NewEncoder(input), in: bufio.NewReaderSize(output, 512<<10)}
	if c.init() != nil {
		return "unavailable"
	}
	if probe {
		state, err := c.call(ctx, "phone_status", json.RawMessage("{}"))
		if err == nil && string(state) == `{"state":"stale"}` {
			return "verified"
		}
		return "unavailable"
	}
	if err := phoneModel(ctx, c.call); err != nil {
		if err == errPhoneSignedOut {
			return "signed_out"
		}
		return "unavailable"
	}
	// Only the Android controller can attest to success. The app checks
	// its final state for this UUID, even on a timeout or broken model call.
	return "finished"
}

type phoneClient struct {
	in  *bufio.Reader
	out *json.Encoder
	seq int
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
			if a.App != "com.android.settings" {
				return nil, errPhone
			}
		case "done":
			if a.Evidence != "Dark theme" {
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
	if c.request("tools/call", map[string]any{"name": name, "arguments": args}, &result) != nil || result.IsError || len(result.Content) != 1 || result.Content[0].Type != "text" || ctx.Err() != nil {
		return nil, errPhone
	}
	data := json.RawMessage(result.Content[0].Text)
	var observation struct {
		State, Task string
		Apps        map[string]string
	}
	if json.Unmarshal(data, &observation) != nil {
		return nil, errPhone
	}
	if observation.State == "" {
		if observation.Task != "Turn on dark theme" || len(observation.Apps) != 1 || observation.Apps["com.android.settings"] != "Settings" {
			return nil, errPhone
		}
	} else {
		// Never forward other fields from a status message to the model.
		return json.Marshal(map[string]string{"state": observation.State})
	}
	return data, nil
}
