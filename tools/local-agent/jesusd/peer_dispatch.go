package main

import (
	"context"
	"encoding/json"
	"slices"
)

func (t *replyTarget) authorized(thread string) bool {
	h := &t.daemon.peers
	h.mu.Lock()
	defer h.mu.Unlock()
	return t.route != nil && t.route.lifetime.Err() == nil && h.route == t.route && h.state.ProjectID == t.project && h.state.EnvironmentID == t.env && h.state.thread(thread) != nil
}

// files returns the attachment client as it is now, or nil unless this target
// is still the active selection and the client created the thread. The copy
// has its own token, so a later pairing can't change a command in flight.
func (t *replyTarget) files(thread string) *replyAPI {
	h := &t.daemon.peers
	h.mu.Lock()
	defer h.mu.Unlock()
	s := h.state
	if t.route == nil || h.route != t.route || t.route.lifetime.Err() != nil || s.Removing || s.EnvironmentID != t.env || s.ProjectID != t.project || s.FileToken == "" {
		return nil
	}
	if known := s.thread(thread); known == nil || !known.Client {
		return nil
	}
	api := *t.route.api
	api.token = s.FileToken
	return &api
}

func (s peerState) thread(id string) *peerThread {
	for i := range s.Threads {
		if s.Threads[i].ID == id {
			return &s.Threads[i]
		}
	}
	return nil
}

func (s peerState) resolve(r *cardRequest) error {
	if r.MessageID == "" {
		return nil
	}
	for _, pair := range s.Prompts {
		if pair.Thread == r.ThreadID && pair.Client == r.MessageID {
			// A queued prompt may already have moved. bindPrompt verifies
			// the requested turn against the server's user message.
			r.MessageID = pair.Prompt
			if r.TurnID == "" {
				r.TurnID = pair.Run
			} else if r.TurnID != pair.Run {
				r.originalTurn = pair.Run
			}
			return nil
		}
	}
	// Messages sent with the attachment client keep their original id.
	return nil
}

// Only threads opened here in the chosen project can receive follow-ups.
// Never treat a route from another app or a stale card as authority.
func (t *replyTarget) remote(ctx context.Context, r *cardRequest) error {
	h := &t.daemon.peers
	// Serialize sends without holding the settings lock across network IO.
	// Disconnect can always invalidate a pending operation.
	if !r.Attach {
		if !h.dispatch.TryLock() {
			return refused
		}
		defer h.dispatch.Unlock()
	}
	s, route := h.snapshot()
	if route == nil || route.lifetime.Err() != nil || s.Removing || s.EnvironmentID != t.env || s.ProjectID == "" || s.Grant == "" {
		return refused
	}
	// A new card belongs to the exact selection the person reviewed.
	// Its id is rotated when changing project, unlinking or pairing again.
	if r.ThreadID == "" && (s.RouteID == "" || r.RouteID != s.RouteID) {
		return refused
	}
	thread := s.thread(r.ThreadID)
	if r.ThreadID != "" && thread == nil {
		return refused
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stop := context.AfterFunc(route.lifetime, cancel)
	defer stop()
	bridge, err := t.api.bridge(ctx, s.Grant)
	if err != nil {
		return err
	}
	t.bridge, t.route, t.project, t.label = bridge, route, s.ProjectID, s.Label
	fresh := r.ThreadID == ""
	if r.ModelSelection != nil && !bridge.models(ctx, t.env, s.mode()).supports(*r.ModelSelection) {
		return modelUnavailable
	}
	t.capped = s.mode() != fullAccess
	file := r.Context != nil && (len(r.Context.Picture) > 0 || r.Context.File != nil)
	client := fresh && file || thread != nil && thread.Client
	// Read through the link even when file access has expired. A missing
	// session must never change the authority used for Stop or a follow-up.
	// Stop looks up the current session itself, as this stream can outlive it.
	t.fileThread = client
	if r.Attach {
		if r.MessageID == "" && r.TurnID == "" {
			return refused
		}
		return s.resolve(r)
	}
	original := r.MessageID
	if client || file {
		// The link cannot carry files. Confirm that the link itself is
		// still authorized before using the separate, opt-in file session.
		if s.FileToken == "" {
			return refused
		}
		projects, err := bridge.projects(ctx, t.env)
		if err != nil {
			return err
		}
		if !slices.ContainsFunc(projects, func(p peerProject) bool { return p.ID == s.ProjectID }) {
			return refused
		}
		direct := *route.api
		direct.token = s.FileToken
		if err := t.dispatchFiles(ctx, r, &direct); err != nil {
			if err == unauthorized {
				return t.expireFiles(direct.token)
			}
			return err
		}
	} else {
		access := s.mode()
		submit := func() (peerRun, error) {
			if fresh {
				return bridge.launch(ctx, t.env, s.ProjectID, r.prompt(), r.CommandID, access, r.ModelSelection)
			}
			return bridge.send(ctx, t.env, r.ThreadID, r.prompt(), r.CommandID)
		}
		run, err := submit()
		if err == modeRefused && access != peerAccess {
			// The link there has less access than was approved here, or the machine is managed.
			// Nothing has started. Settings and the card say so from now on.
			if err := t.capLink(s.RouteID); err != nil {
				return err
			}
			access = peerAccess
			run, err = submit()
		}
		if err == modeRefused {
			return refused
		}
		// A missing answer is ambiguous. Reuse T3's idempotency key once,
		// never downgrade it to a definitive refusal after a lost reply.
		if err == disconnected && ctx.Err() == nil {
			run, err = submit()
			if err != nil {
				return disconnected
			}
		}
		if err != nil {
			return err
		}
		if !routeID.MatchString(run.ThreadID) || !turnID.MatchString(run.RunID) || (!fresh && run.ThreadID != r.ThreadID) {
			return disconnected
		}
		r.ThreadID, r.TurnID, r.MessageID = run.ThreadID, run.RunID, run.MessageID
	}
	return t.remember(r, original, s.RouteID, fresh, client)
}

// capLink remembers that this link gives no full access. Only linking again can raise it.
func (t *replyTarget) capLink(selection string) error {
	h := &t.daemon.peers
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.route != t.route || t.route.lifetime.Err() != nil || h.state.RouteID != selection {
		return disconnected
	}
	s := h.state
	s.Access = peerAccess
	if t.daemon.savePeer(s) != nil {
		return disconnected
	}
	t.capped = true
	return nil
}

// Only a definitive 401 invalidates the attachment session. An old stream
// cannot discard credentials paired while its Stop was in flight.
func (t *replyTarget) expireFiles(token string) error {
	h := &t.daemon.peers
	h.mu.Lock()
	defer h.mu.Unlock()
	current := h.state
	if h.route == t.route && current.FileToken == token && !current.Removing {
		current.FileToken = ""
		if t.daemon.savePeer(current) != nil {
			return disconnected
		}
	}
	return refused
}

func (t *replyTarget) remember(r *cardRequest, original, selection string, fresh, client bool) error {
	h, route := &t.daemon.peers, t.route
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.route != route || route.lifetime.Err() != nil || h.state.RouteID != selection {
		return disconnected
	}
	s := h.state
	changed := false
	if original != r.MessageID {
		pair := peerPrompt{r.ThreadID, original, r.MessageID, r.TurnID}
		if !slices.Contains(s.Prompts, pair) {
			s.Prompts = append(s.Prompts, pair)
			if len(s.Prompts) > 128 {
				s.Prompts = s.Prompts[len(s.Prompts)-128:]
			}
			changed = true
		}
	}
	if fresh && s.thread(r.ThreadID) == nil {
		changed = true
		s.Threads = append(s.Threads, peerThread{r.ThreadID, client})
		if len(s.Threads) > 200 {
			s.Threads = s.Threads[len(s.Threads)-200:]
		}
	}
	if changed && t.daemon.savePeer(s) != nil {
		return disconnected
	}
	return nil
}

func (t *replyTarget) dispatchFiles(ctx context.Context, r *cardRequest, direct *replyAPI) error {
	if _, err := t.route.api.identity(ctx, t.env); err != nil {
		return err
	}
	type project struct {
		ID                    string
		DefaultModelSelection json.RawMessage
		ArchivedAt            *string
	}
	type thread struct {
		ID, ProjectID, RuntimeMode, InteractionMode string
		DeletedAt, ArchivedAt                       *string
	}
	var sh struct {
		Projects []project
		Threads  []thread
	}
	if err := direct.get(ctx, "/api/orchestration/shell", &sh); err != nil {
		return err
	}
	state, _ := t.daemon.peers.snapshot()
	mode := state.mode()
	matches := func(th thread) bool { return th.ID == r.ThreadID }
	allowed := func() bool {
		i := slices.IndexFunc(sh.Threads, matches)
		if i < 0 {
			return false
		}
		th := sh.Threads[i]
		return th.ProjectID == t.project && th.DeletedAt == nil && th.ArchivedAt == nil && (mode == fullAccess || th.RuntimeMode == peerAccess) && th.InteractionMode == "default"
	}
	if r.ThreadID == "" {
		i := slices.IndexFunc(sh.Projects, func(p project) bool {
			return p.ID == t.project && p.ArchivedAt == nil
		})
		if i < 0 {
			return refused
		}
		r.ThreadID = relatedID(r.CommandID, "remote-thread")
		// A lost acknowledgement must still permit attach after restart.
		// The thread ID is derived from the command ID, and the client
		// preserves the phone's message ID. Never adopt a foreign thread.
		if slices.ContainsFunc(sh.Threads, matches) {
			known := state.thread(r.ThreadID)
			if known == nil || !known.Client || !allowed() {
				return refused
			}
		}
		if err := t.remember(r, r.MessageID, r.RouteID, true, true); err != nil {
			return err
		}
		model := r.creationModel(sh.Projects[i].DefaultModelSelection)
		if err := direct.dispatch(ctx, map[string]any{"type": "thread.create", "commandId": relatedID(r.CommandID, "remote-create"), "threadId": r.ThreadID, "projectId": t.project, "title": "From phone", "modelSelection": model, "runtimeMode": mode, "interactionMode": "default", "branch": nil, "worktreePath": nil, "createdBy": "user", "creationSource": "mobile"}); err != nil {
			// The deterministic ID is still available to a replay, but a
			// lost acknowledgement is not proof that the thread exists.
			r.ThreadID = ""
			return err
		}
	} else if !allowed() {
		return refused
	}
	cmd, err := r.message(ctx, direct)
	if err != nil {
		return err
	}
	// Uploading can take time. Recheck even newly created threads as
	// thread.create can also be an idempotent replay of an older request.
	sh.Threads = nil
	if err := direct.get(ctx, "/api/orchestration/shell", &sh); err != nil {
		return err
	}
	if !allowed() {
		return refused
	}
	return direct.dispatch(ctx, cmd)
}
