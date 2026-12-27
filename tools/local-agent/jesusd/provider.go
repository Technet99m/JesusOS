package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"image/jpeg"
	"io"
	"net"
	"strings"
	"time"
)

const maxVisionRequest = 480 << 10

// Login and an authenticated model call may not overlap. T3 thread operations
// remain usable while the owner is signing in.
var providerSlot = make(chan struct{}, 1)

func handleProvider(conn net.Conn, operation string, line []byte) {
	select {
	case providerSlot <- struct{}{}:
		defer func() { <-providerSlot }()
	case <-time.After(5 * time.Second):
		conn.SetWriteDeadline(time.Now().Add(replyTime))
		if operation == "login" {
			io.WriteString(conn, "{\"signedIn\":false}\n")
		} else {
			io.WriteString(conn, "{\"error\":\"busy\"}\n")
		}
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 16*time.Minute)
	defer cancel()
	if operation == "login" {
		login(ctx, conn)
		return
	}
	// A disconnect, Stop or another request revokes this operation.
	go func() { var one [1]byte; conn.Read(one[:]); cancel() }()
	if operation == "phone" || operation == "manual" {
		var args struct{ ThreadID string }
		if json.Unmarshal(line, &args) != nil {
			return
		}
		state := runPhoneTask(ctx, args.ThreadID, operation)
		conn.SetWriteDeadline(time.Now().Add(replyTime))
		json.NewEncoder(conn).Encode(map[string]string{"state": state})
		return
	}
	if operation == "preflight" {
		checks := preflight(ctx)
		// No observation or action. A nonexistent grant must be refused.
		short, end := context.WithTimeout(ctx, 4*time.Second)
		checks["controller"] = withController(short, "00000000-0000-4000-8000-000000000000", "preflight") == "verified"
		end()
		conn.SetWriteDeadline(time.Now().Add(replyTime))
		json.NewEncoder(conn).Encode(checks)
		return
	}
	ctx, stop := context.WithTimeout(ctx, 3*time.Minute)
	defer stop()
	answer, problem := cameraAnswer(ctx, line)
	conn.SetWriteDeadline(time.Now().Add(replyTime))
	json.NewEncoder(conn).Encode(map[string]string{"answer": answer, "error": problem})
}

func cameraAnswer(ctx context.Context, line []byte) (string, string) {
	var request struct {
		Question string
		Frame    []byte
	}
	if json.Unmarshal(line, &request) != nil || strings.TrimSpace(request.Question) == "" || len(request.Question) > 16000 || len(request.Frame) > 300*1024 {
		return "", "invalid"
	}
	defer clear(request.Frame)
	config, err := jpeg.DecodeConfig(bytes.NewReader(request.Frame))
	if err != nil || config.Width < 1 || config.Height < 1 || config.Width > 1024 || config.Height > 1024 {
		return "", "invalid"
	}
	if !signedIn(ctx) {
		return "", "signed_out"
	}
	result, err := vision(ctx, request.Question, request.Frame)
	if errors.Is(err, errVisionSignedOut) {
		return "", "signed_out"
	}
	if err != nil || strings.TrimSpace(result) == "" || len(result) > 32000 {
		return "", "unavailable"
	}
	return result, ""
}
