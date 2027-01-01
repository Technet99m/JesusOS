package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Only one machine and one project can be selected. The Android cache
// contains labels and identifiers only, never a bearer or a pairing code.
type peerState struct {
	Removing                               bool
	Origin, CA, Address                    string
	EnvironmentID, Label, Grant, FileToken string
	ProjectID, Project, RouteID            string
	// The access of both the link and the grant. A file without it is from before full access.
	Access  string `json:",omitempty"`
	Threads []peerThread
	Prompts []peerPrompt
}

// mode is the one for new threads on the linked machine, never above what the user approved there.
func (s peerState) mode() string {
	if s.Access == fullAccess {
		return fullAccess
	}
	return peerAccess
}

// A thread created by the attachment client can't be continued with
// t3_thread_send if the link has less access. Keep the original authority
// fixed for every follow-up. Never retry a refused command on another route.
type peerThread struct {
	ID     string
	Client bool
}

// T3 assigns its own prompt id for MCP calls. Retain only identifiers so
// a card can attach by its original UUID after process or device restart.
type peerPrompt struct{ Thread, Client, Prompt, Run string }

type peerHub struct {
	dispatch       sync.Mutex
	settings       sync.Mutex
	cancelSettings context.CancelFunc
	mu             sync.Mutex
	state          peerState
	route          *peerRoute
}

func (d *daemon) savePeer(state peerState) error {
	b, err := json.Marshal(state)
	if err != nil || publish(filepath.Join(d.base, "reply-link.json"), b) != nil {
		return refused
	}
	d.peers.state = state
	return nil
}

// T3 stores its own copy of the relay URL. Clearing only the in-memory route
// would leave the web client and unlink free to contact an unrelated process.
// Run with T3 stopped. If the database itself can't be secured, fail closed.
func (d *daemon) preparePeer(ctx context.Context, guard string) error {
	restoreErr := d.restorePeer()
	h := &d.peers
	s, route := h.state, h.route
	var env, endpoint string
	if route != nil {
		env, endpoint = s.EnvironmentID, "http://"+route.addr
	}
	dir := filepath.Join(d.base, "userdata")
	st, err := os.Lstat(filepath.Join(dir, "statev2.sqlite"))
	if !os.IsNotExist(err) {
		if err != nil || !st.Mode().IsRegular() {
			route.close()
			return refused
		}
		ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
		defer cancel()
		cmd := exec.CommandContext(ctx, guard, env, endpoint)
		cmd.Dir, cmd.Env = dir, []string{}
		output, err := cmd.Output()
		if err != nil {
			route.close()
			return refused
		}
		for _, id := range strings.Fields(string(output)) {
			if id == env || env == "" && s.EnvironmentID == "" && routeID.MatchString(id) {
				restoreErr = refused
				s.EnvironmentID = id
			}
		}
	}
	if restoreErr != nil {
		route.close()
		h.route = nil
		h.state = peerState{}
		if routeID.MatchString(s.EnvironmentID) && s.EnvironmentID != "local" {
			h.state = peerState{Removing: true, EnvironmentID: s.EnvironmentID, Label: s.Label, Grant: s.Grant}
		}
	}
	return nil
}

func (d *daemon) restorePeer() error {
	path := filepath.Join(d.base, "reply-link.json")
	st, err := os.Lstat(path)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm() != 0600 || st.Size() > 512<<10 {
		return refused
	}
	b, err := os.ReadFile(path)
	var state peerState
	if err != nil || json.Unmarshal(b, &state) != nil {
		return refused
	}
	if state.Address == "" && state.EnvironmentID == "" {
		return nil
	}
	// Retain only enough information to revoke a valid grant and disconnect.
	d.peers.state = peerState{Removing: true, EnvironmentID: state.EnvironmentID, Label: state.Label, Grant: state.Grant}
	if state.Address == "" {
		return refused
	}
	u, err := peerOrigin(state.Origin)
	if err != nil {
		return refused
	}
	api, err := d.peerHTTPS(u, state.CA)
	if err != nil {
		return err
	}
	route, err := servePeer(u, api, state.EnvironmentID, state.Address)
	if err != nil {
		return err
	}
	if state.Removing {
		route.cancel()
	}
	d.peers.route, d.peers.state = route, state
	return nil
}

type peerRequest struct {
	Action, URL, CA, PairingCode, EnvironmentID, ProjectID string
	Approve                                                bool
}

func (d *daemon) peerCommand(line []byte) []byte {
	var in struct {
		Operation string
		Peer      peerRequest
	}
	dec := json.NewDecoder(bytes.NewReader(line))
	dec.DisallowUnknownFields()
	if dec.Decode(&in) != nil || in.Operation != "peer" || len(in.Peer.CA) > 16384 || len(in.Peer.PairingCode) > 4096 || len(in.Peer.URL) > 2048 {
		return failure(errRequest)
	}
	if _, err := dec.Token(); err != io.EOF {
		return failure(errRequest)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 85*time.Second)
	defer cancel()
	projects, err := d.configurePeer(ctx, in.Peer)
	if err != nil {
		return failure(errUnavailable)
	}
	s, _ := d.peers.snapshot()
	choices := []map[string]string{}
	for _, p := range projects {
		if len(choices) < 100 && routeID.MatchString(p.ID) && len(p.Title) <= 512 {
			choices = append(choices, map[string]string{"id": p.ID, "title": p.Title})
		}
	}
	access := ""
	if s.EnvironmentID != "" && !s.Removing {
		access = s.mode()
	}
	b, err := json.Marshal(map[string]any{"access": access, "environmentId": s.EnvironmentID, "label": s.Label, "origin": s.Origin, "routeId": s.RouteID, "projectId": s.ProjectID, "project": s.Project, "projects": choices, "attachments": s.FileToken != "", "removing": s.Removing})
	if err != nil {
		return failure(errInternal)
	}
	return append(b, '\n')
}

func (h *peerHub) snapshot() (peerState, *peerRoute) {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.state, h.route
}

// Serialize changes, but do not make a live stream or disconnect wait on
// the remote project list. A disconnect cancels that request before waiting
// for its cleanup. Keep status available while the network is down.
func (d *daemon) configurePeer(ctx context.Context, r peerRequest) ([]peerProject, error) {
	if r.Action == "status" {
		return nil, nil
	}
	h := &d.peers
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	h.mu.Lock()
	if !h.settings.TryLock() {
		if r.Action != "unlink" || r.EnvironmentID == "" || r.EnvironmentID != h.state.EnvironmentID || h.cancelSettings == nil {
			h.mu.Unlock()
			return nil, refused
		}
		h.cancelSettings()
		h.mu.Unlock()
		h.settings.Lock()
		h.mu.Lock()
	}
	if r.Action != "unlink" {
		h.cancelSettings = cancel
	}
	s, active := h.state, h.route
	h.mu.Unlock()
	defer func() {
		h.mu.Lock()
		h.cancelSettings = nil
		h.settings.Unlock()
		h.mu.Unlock()
	}()
	// Only the settings owner can change routes. Dispatch can still add
	// thread IDs, so merge them under mu when updating an existing link.
	setRoute := func(next peerState, route *peerRoute) error {
		h.mu.Lock()
		defer h.mu.Unlock()
		if err := d.savePeer(next); err != nil {
			return err
		}
		h.route = route
		return nil
	}
	if s.Removing && r.Action != "unlink" {
		return nil, refused
	}
	if r.Action != "link" && (s.EnvironmentID == "" || r.EnvironmentID != s.EnvironmentID && r.Action != "projects") {
		return nil, refused
	}
	if r.Action == "unlink" {
		// Disable use before talking to either server. Retain the address
		// until the local T3 has forgotten it, even across a failed unlink.
		if active != nil {
			active.cancel()
		}
		pending := peerState{Removing: true, Grant: s.Grant, Origin: s.Origin, CA: s.CA, Address: s.Address, EnvironmentID: s.EnvironmentID, Label: s.Label}
		if setRoute(pending, active) != nil {
			return nil, refused
		}
	}
	scopes := []string{"orchestration:read", "orchestration:operate"}
	if r.Action == "link" || r.Action == "unlink" {
		scopes = append(scopes, "access:write", "access:read")
	}
	if r.Action == "link" {
		// Whoever approves a grant needs its scopes.
		scopes = append(scopes, "settings:write", "source-control:write")
	}
	api, release, err := d.replyAPI(ctx, scopes...)
	if err != nil {
		return nil, err
	}
	defer release()
	switch r.Action {
	case "link":
		if !r.Approve || r.PairingCode == "" || s.EnvironmentID != "" {
			return nil, refused
		}
		origin, err := peerOrigin(r.URL)
		if err != nil {
			return nil, err
		}
		peer, err := d.peerHTTPS(origin, r.CA)
		if err != nil {
			return nil, err
		}
		remote, err := peer.identity(ctx, "")
		if err != nil {
			peer.client.CloseIdleConnections()
			return nil, err
		}
		route, err := servePeer(origin, peer, remote.EnvironmentID, "")
		if err != nil {
			peer.client.CloseIdleConnections()
			return nil, err
		}
		defer func() {
			if _, current := h.snapshot(); route != current {
				route.close()
			}
		}()
		// Never replace a link created through the ordinary T3 settings.
		var existing struct {
			Links []struct{ EnvironmentID string }
		}
		if api.call(ctx, "peerLinks.list", map[string]any{}, &existing) != nil {
			return nil, refused
		}
		for _, link := range existing.Links {
			if link.EnvironmentID == remote.EnvironmentID {
				return nil, refused
			}
		}
		s = peerState{Origin: origin.String(), CA: r.CA, Address: route.addr, EnvironmentID: remote.EnvironmentID, Label: remote.Label}
		// Record the endpoint before T3 can persist a credential for it.
		if setRoute(s, route) != nil {
			return nil, refused
		}
		var link struct{ EnvironmentID, Access string }
		access := fullAccess
		ask := func() error {
			return api.call(ctx, "peerLinks.link", map[string]any{"url": "http://" + route.addr, "pairingCode": r.PairingCode, "access": access}, &link)
		}
		// A code made for less is refused before it is used. Then link with what it allows, and say so.
		if err = ask(); err == refused && ctx.Err() == nil {
			access = peerAccess
			err = ask()
		}
		if err != nil || link.EnvironmentID != s.EnvironmentID || link.Access != access {
			if err == refused {
				_ = setRoute(peerState{}, nil)
			}
			return nil, refused
		}
		s.Grant, s.Access, err = api.approveBridge(ctx, access)
		if err != nil {
			return nil, err
		}
		if setRoute(s, route) != nil {
			if api.revokeBridge(context.WithoutCancel(ctx), s.Grant) != nil {
				// The store failed. Keep the grant for another unlink in this process.
				route.cancel()
				h.mu.Lock()
				h.state.Grant = s.Grant
				h.state.Removing = true
				h.mu.Unlock()
			}
			return nil, refused
		}
	case "unlink":
		if s.Grant != "" {
			if err := api.revokeBridge(ctx, s.Grant); err != nil {
				return nil, err
			}
			pending, _ := h.snapshot()
			pending.Grant = ""
			if setRoute(pending, active) != nil {
				return nil, refused
			}
		}
		var result struct{ Removed bool }
		if err := api.call(ctx, "peerLinks.unlink", map[string]any{"environmentId": s.EnvironmentID}, &result); err != nil {
			return nil, err
		}
		if err := setRoute(peerState{}, nil); err != nil {
			return nil, err
		}
		active.close()
		return nil, nil
	case "projects", "select", "attachments":
	default:
		return nil, refused
	}
	b, err := api.bridge(ctx, s.Grant)
	if err != nil {
		return nil, err
	}
	projects, err := b.projects(ctx, s.EnvironmentID)
	if err != nil {
		return nil, err
	}
	if r.Action == "select" {
		for _, p := range projects {
			if p.ID == r.ProjectID && routeID.MatchString(p.ID) && len(p.Title) <= 512 {
				if !h.dispatch.TryLock() {
					return nil, refused
				}
				defer h.dispatch.Unlock()
				h.mu.Lock()
				defer h.mu.Unlock()
				if ctx.Err() != nil || active != h.route {
					return nil, refused
				}
				s = h.state
				if s.ProjectID != p.ID || s.RouteID == "" {
					s.RouteID = secret()
					s.Threads = nil
					s.Prompts = nil
				}
				s.ProjectID, s.Project = p.ID, p.Title
				return nil, d.savePeer(s)
			}
		}
		return nil, refused
	}
	if r.Action == "attachments" {
		if r.PairingCode == "" || s.FileToken != "" || s.ProjectID == "" {
			return nil, refused
		}
		if _, err := active.api.identity(ctx, s.EnvironmentID); err != nil {
			return nil, err
		}
		token, err := active.api.pairFiles(ctx, r.PairingCode)
		if err != nil {
			return nil, err
		}
		h.mu.Lock()
		defer h.mu.Unlock()
		if ctx.Err() != nil || active != h.route {
			return nil, refused
		}
		s = h.state
		s.FileToken = token
		return nil, d.savePeer(s)
	}
	return projects, nil
}

// Native linked launches reject attachments on 0.1.18. The optional
// second code grants a separate client session only for this exact origin.
func (a *replyAPI) pairFiles(ctx context.Context, code string) (string, error) {
	params := url.Values{}
	for k, v := range map[string]string{"grant_type": "urn:ietf:params:oauth:grant-type:token-exchange", "subject_token_type": "urn:t3:params:oauth:token-type:environment-bootstrap", "subject_token": code, "requested_token_type": "urn:ietf:params:oauth:token-type:access_token", "scope": "orchestration:read orchestration:operate", "client_label": "Phone attachments", "client_device_type": "mobile"} {
		params.Set(k, v)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.origin+"/oauth/token", strings.NewReader(params.Encode()))
	if err != nil {
		return "", refused
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	resp, err := a.client.Do(req)
	if err != nil {
		return "", disconnected
	}
	defer resp.Body.Close()
	var auth struct {
		Token string `json:"access_token"`
		Type  string `json:"token_type"`
		Scope string
	}
	if resp.StatusCode != 200 || json.NewDecoder(io.LimitReader(resp.Body, 16<<10)).Decode(&auth) != nil || auth.Type != "Bearer" || auth.Token == "" {
		return "", refused
	}
	if len(strings.Fields(auth.Scope)) != 2 || !strings.Contains(" "+auth.Scope+" ", " orchestration:read ") || !strings.Contains(" "+auth.Scope+" ", " orchestration:operate ") {
		return "", refused
	}
	return auth.Token, nil
}

// Revoke only the exact local grant. A token from the optional remote
// client must never be sent to this endpoint, even when disconnecting.
func (a *replyAPI) revokeBridge(ctx context.Context, grant string) error {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	client, err := a.local()
	if err != nil {
		return err
	}
	body := url.Values{"token": {grant}, "token_type_hint": {"access_token"}}
	r, err := http.NewRequestWithContext(ctx, http.MethodPost, a.origin+"/oauth/mcp/revoke", strings.NewReader(body.Encode()))
	if err != nil {
		return err
	}
	r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	response, err := client.Do(r)
	if err != nil {
		return disconnected
	}
	response.Body.Close()
	return peerStatus(response.StatusCode)
}
