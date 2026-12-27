// Offline acceptance only. This is a local MCP protocol client, never part of the agent.
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"regexp"
	"slices"
	"strings"
)

type object = map[string]any

func require(ok bool, stage string) {
	if !ok {
		fmt.Println("stage=phone-" + stage + " failed")
		os.Exit(1)
	}
}
func main() {
	require(os.Getuid() == 5901 && os.Getgid() == 5901, "uid")
	cmd := exec.Command("/usr/local/bin/phone-mcp")
	cmd.Stderr = os.Stderr
	input, err := cmd.StdinPipe()
	require(err == nil, "stdin")
	output, err := cmd.StdoutPipe()
	require(err == nil && cmd.Start() == nil, "spawn")
	send := json.NewEncoder(input)
	read := json.NewDecoder(io.LimitReader(output, 32<<20))
	seq := 0
	call := func(method string, params object) object {
		seq++
		require(send.Encode(object{"jsonrpc": "2.0", "id": seq, "method": method, "params": params}) == nil, "send")
		var reply struct {
			ID     int
			Result object
			Error  object
		}
		require(read.Decode(&reply) == nil && reply.ID == seq && reply.Error == nil && reply.Result != nil, "rpc")
		return reply.Result
	}
	init := call("initialize", object{"protocolVersion": "2025-06-18", "capabilities": object{}, "clientInfo": object{"name": "phone-check", "version": "1"}})
	require(init["serverInfo"] != nil, "initialize")
	require(send.Encode(object{"jsonrpc": "2.0", "method": "notifications/initialized"}) == nil, "notify")
	tool := func(name string, args object) object {
		res := call("tools/call", object{"name": name, "arguments": args})
		require(res["isError"] != true, name)
		var data object
		blocks, ok := res["content"].([]any)
		require(ok, "content")
		for _, b := range blocks {
			block, ok := b.(object)
			require(ok, "type")
			if block["type"] == "text" {
				v, ok := block["text"].(string)
				require(ok && json.Unmarshal([]byte(v), &data) == nil, "decode")
			}
		}
		require(data != nil, "response")
		if data["screen"] != nil {
			require(len(blocks) == 2, "image")
		}
		return data
	}
	status := tool("phone_status", object{})
	require(status["state"] == "queued", "queued")
	fmt.Println("stage=phone-status queued")
	task := tool("phone_observe", object{})
	require(task["step"] == float64(1) && task["screen"] == nil && task["id"] != nil, "observe")
	fmt.Println("stage=phone-observe pass")
	pkg := "org.jesusos.phonepractice"
	parcel := len(os.Args) == 2 && os.Args[1] == "parcel"
	if parcel {
		require(task["task"] == "Open Test Parcel and tap Track. Check whether the status is Delivered.", "request")
		pkg = "org.jesusos.testparcel"
	}
	launch := object{"id": task["id"], "action": "launch", "app": pkg}
	next := tool("phone_act", launch)
	screen, ok := next["screen"].(object)
	require(ok && screen["package"] == pkg && next["id"] != task["id"] && next["step"] == float64(2), "launch")
	fmt.Println("stage=phone-launch image and nodes")
	require(tool("phone_act", launch)["state"] == "stale", "replay")
	fmt.Println("stage=phone-replay rejected")
	if parcel {
		require(lookup(screen, "Ready") != nil, "ready")
		track := lookup(screen, "Track")
		require(track != nil, "track")
		result := tool("phone_act", object{"id": next["id"], "action": "tap", "node": track})
		page, ok := result["screen"].(object)
		require(ok && page["package"] == pkg, "response")
		evidence := "Delivered"
		if lookup(page, "Pending") != nil {
			evidence = "Pending"
		}
		require(lookup(page, evidence) != nil && lookup(page, "Ready") == nil, "status")
		done := tool("phone_act", object{"id": result["id"], "action": "done", "evidence": evidence})
		require(done["state"] == "done", "completion")
		fmt.Println("stage=phone-track observed")
	}
	if len(os.Args) == 2 && (os.Args[1] == "secure" || os.Args[1] == "dialog") {
		// Exercise the product transport without model credentials. Use only
		// controls advertised by this live fixture and the requested code.
		request, _ := task["task"].(string)
		wanted := regexp.MustCompile(`code ([0-9]{5})\b`).FindStringSubmatch(request)
		require(len(wanted) == 2, "request")
		expected := "protected"
		if os.Args[1] == "dialog" {
			expected = "window"
		}
		for step := 0; step < 8; step++ {
			page, ok := next["screen"].(object)
			require(ok && page["package"] == pkg, "fixture")
			nodes, ok := page["nodes"].([]any)
			require(ok, "fixture-nodes")
			var row, list any
			for _, item := range nodes {
				node := item.(object)
				label, _ := node["text"].(string)
				actions, _ := node["actions"].([]any)
				if strings.HasSuffix(label, "Code "+wanted[1]) && slices.Contains(actions, any("tap")) {
					row = node["id"]
				}
				if slices.Contains(actions, any("scrollDown")) {
					list = node["id"]
				}
			}
			if row != nil {
				next = tool("phone_act", object{"id": next["id"], "action": "tap", "node": row})
				break
			}
			require(list != nil, "no-row")
			next = tool("phone_act", object{"id": next["id"], "action": "scrollDown", "node": list})
		}
		require(len(next) == 1 && next["state"] == expected, "refusal")
		fmt.Println("stage=phone-" + expected + " blocked")
	}
	input.Close()
	require(cmd.Wait() == nil, "exit")
}

func lookup(screen object, text string) any {
	nodes, ok := screen["nodes"].([]any)
	require(ok, "nodes")
	var match any
	for _, item := range nodes {
		node, ok := item.(object)
		require(ok, "node")
		if node["text"] == text || node["label"] == text {
			require(match == nil, "ambiguous")
			match = node["id"]
		}
	}
	return match
}
