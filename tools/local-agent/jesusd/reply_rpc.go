package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"jesusos.org/t3bridge/ws"
)

// A card owns a short-lived session. Neither the WebView cookie nor its
// general-purpose bearer leaves the gateway. There is no provider process
// or terminal attached to this socket.
type replyAPI struct {
	client        *http.Client
	origin, token string
}

var refused = errors.New("T3 refused the command")
var unauthorized = errors.New("T3 session expired")
var disconnected = errors.New("T3 disconnected")

func (d *daemon) replyAPI(ctx context.Context, scopes ...string) (*replyAPI, func(), error) {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	args := []string{"--ttl", "30m", "--label", "On-screen reply", "--json"}
	for _, scope := range scopes {
		args = append(args, "--scope", scope)
	}
	out, err := d.auth(ctx, "issue", args...)
	var session struct{ SessionID, Token string }
	if err != nil || json.Unmarshal(out, &session) != nil || session.Token == "" || session.SessionID == "" || strings.HasPrefix(session.SessionID, "-") {
		return nil, nil, disconnected
	}
	transport := &http.Transport{DisableCompression: true, ResponseHeaderTimeout: 12 * time.Second,
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) { return d.dialT3(ctx) }}
	client := &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	return &replyAPI{client, fmt.Sprintf("http://127.0.0.1:%d", d.port), session.Token}, func() {
		transport.CloseIdleConnections()
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		d.auth(ctx, "revoke", session.SessionID)
	}, nil
}

func (a *replyAPI) request(ctx context.Context, path string) (*http.Request, error) {
	r, err := http.NewRequestWithContext(ctx, http.MethodGet, a.origin+path, nil)
	if err == nil {
		if a.token != "" {
			r.Header.Set("Authorization", "Bearer "+a.token)
		}
		r.Header.Set("X-T3-Orchestration-Protocol", "2")
	}
	return r, err
}
func (a *replyAPI) get(ctx context.Context, path string, result any) error {
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	req, err := a.request(ctx, path)
	if err != nil {
		return err
	}
	resp, err := a.client.Do(req)
	if err != nil {
		return disconnected
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusUnauthorized && a.token != "" && path == "/api/orchestration/shell" {
		return unauthorized
	}
	if resp.StatusCode != http.StatusOK {
		return refused
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 16<<20)).Decode(result)
}

type effectMessage struct {
	Tag       string `json:"_tag"`
	RequestID string `json:"requestId"`
	Values    []json.RawMessage
	Exit      struct {
		Tag   string `json:"_tag"`
		Value json.RawMessage
		Cause json.RawMessage
	}
}

func (a *replyAPI) open(ctx context.Context) (*ws.Socket, error) {
	req, err := a.request(ctx, "/ws?orchestrationProtocol=2")
	if err != nil {
		return nil, err
	}
	sock, status, err := ws.Open(a.client, req, 16<<20)
	if status == http.StatusUnauthorized {
		return nil, unauthorized
	}
	if status == http.StatusForbidden {
		return nil, refused
	}
	if err != nil {
		return nil, disconnected
	}
	return sock, nil
}
func writeRPC(s *ws.Socket, tag string, payload any) error {
	data, err := json.Marshal(map[string]any{"_tag": "Request", "id": "1", "tag": tag, "payload": payload, "headers": []any{}})
	if err != nil {
		return err
	}
	return s.Send(data)
}
func readRPC(s *ws.Socket) ([]effectMessage, error) {
	data, err := s.Read()
	if err != nil {
		return nil, disconnected
	}
	var batch []effectMessage
	if bytes.HasPrefix(bytes.TrimSpace(data), []byte("[")) {
		err = json.Unmarshal(data, &batch)
	} else {
		batch = make([]effectMessage, 1)
		err = json.Unmarshal(data, &batch[0])
	}
	if err != nil {
		return nil, disconnected
	}
	for _, m := range batch {
		if m.Tag == "Defect" || m.Tag == "ClientProtocolError" {
			return nil, disconnected
		}
	}
	return batch, nil
}

// One request per socket avoids multiplexing the lifetimes of a long reply,
// a stop and a short command. Losing an Exit does not imply rejection.
func (a *replyAPI) call(ctx context.Context, tag string, payload any, result any) error {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	s, err := a.open(ctx)
	if err != nil {
		return err
	}
	defer s.Close()
	if writeRPC(s, tag, payload) != nil {
		return disconnected
	}
	for {
		batch, err := readRPC(s)
		if err != nil {
			return err
		}
		for _, m := range batch {
			if m.Tag != "Exit" || m.RequestID != "1" {
				continue
			}
			if m.Exit.Tag != "Success" {
				if tag == "orchestration.dispatchCommand" {
					return disconnected
				}
				return refused
			}
			if result != nil {
				return json.Unmarshal(m.Exit.Value, result)
			}
			return nil
		}
	}
}

func (a *replyAPI) dispatch(ctx context.Context, command map[string]any) error {
	return a.call(ctx, "orchestration.dispatchCommand", command, nil)
}

func (a *replyAPI) upload(ctx context.Context, kind, name, mime string, data []byte) (map[string]any, error) {
	info := map[string]any{"type": kind, "name": name, "mimeType": mime, "sizeBytes": len(data)}
	var slot struct{ AttachmentID, RelativeURL string }
	if err := a.call(ctx, "attachments.createUploadUrl", info, &slot); err != nil {
		return nil, err
	}
	if slot.AttachmentID == "" || !strings.HasPrefix(slot.RelativeURL, "/api/attachments/upload/") {
		return nil, refused
	}
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.origin+slot.RelativeURL, bytes.NewReader(data))
	if err != nil {
		return nil, refused
	}
	req.Header.Set("Content-Type", mime)
	resp, err := a.client.Do(req)
	if err != nil {
		return nil, disconnected
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, refused
	}
	info["id"] = slot.AttachmentID
	return info, nil
}
