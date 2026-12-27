package main

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"time"

	"jesusos.org/t3bridge/ws"
)

// call sends one Effect RPC request over T3's WebSocket and waits for its result.
func (a *api) call(ctx context.Context, method string, payload any) error {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	req, err := a.request(ctx, http.MethodGet, "/ws?orchestrationProtocol=2", nil)
	if err != nil {
		return errInternal
	}

	s, status, err := ws.Open(a.http, req, 1<<20)
	if status == http.StatusUnauthorized || status == http.StatusForbidden {
		return errAuth
	}
	if err != nil {
		if status != 0 {
			return errThread
		}
		return wireError(err)
	}
	defer s.Close()
	b, err := json.Marshal(map[string]any{"_tag": "Request", "id": "1", "tag": method,
		"payload": payload, "headers": []any{}})
	if err != nil {
		return errInternal
	}
	if s.Send(b) != nil {
		return errThread
	}
	for {
		b, err := s.Read()
		if err != nil {
			return errThread
		}
		done, err := rpcResult(b)
		if done || err != nil {

			return err
		}
	}
}

type rpcMessage struct {
	Tag       string `json:"_tag"`
	RequestID string `json:"requestId"`
	Exit      struct {
		Tag string `json:"_tag"`
	} `json:"exit"`
}

// rpcResult reads one frame, which holds a message or a batch of them. Only an
// explicit success for our request counts.
func rpcResult(b []byte) (bool, error) {
	var batch []rpcMessage
	if strings.HasPrefix(strings.TrimSpace(string(b)), "[") {
		if json.Unmarshal(b, &batch) != nil {
			return false, errThread
		}
	} else {
		batch = make([]rpcMessage, 1)
		if json.Unmarshal(b, &batch[0]) != nil {
			return false, errThread
		}
	}
	for _, m := range batch {
		switch m.Tag {
		case "Exit":
			if m.RequestID != "1" {
				continue
			}
			if m.Exit.Tag != "Success" {
				return true, errThread
			}
			return true, nil
		case "Defect", "ClientProtocolError":
			return true, errThread
		}
	}
	return false, nil
}
