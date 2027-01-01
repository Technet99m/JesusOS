package main

import (
	"context"
	"encoding/json"
	"slices"
	"strings"
	"time"
)

// A card opts in only when creating a conversation. The ordinary mobile client,
// shared files and follow-ups use the same transport without opting in.
func (a *replyAPI) quickTag(ctx context.Context, thread, command string, on bool) error {
	return a.dispatch(ctx, map[string]any{"type": "thread.tag.set", "commandId": command, "threadId": thread, "tag": quickTag, "tagged": on})
}

type quickThread struct {
	ID, ProjectID, Title, Status       string
	UpdatedAt                          time.Time
	Tags                               []string
	ArchivedAt, DeletedAt, ActiveRunID *string
	PendingRuntimeRequest              any
	PendingBackgroundTasks             []json.RawMessage
	Lineage                            struct{ RelationshipToParent string }
}

func (t quickThread) eligible(project string) bool {
	return project != "" && t.ProjectID == project && t.DeletedAt == nil && t.ArchivedAt == nil &&
		t.Lineage.RelationshipToParent != "subagent" && routeID.MatchString(t.ID) && slices.Contains(t.Tags, quickTag)
}

func (t quickThread) finished() bool {
	return t.Status == "completed" && t.ActiveRunID == nil && t.PendingRuntimeRequest == nil && len(t.PendingBackgroundTasks) == 0
}

func (t quickThread) state() string {
	switch {
	case t.PendingRuntimeRequest != nil:
		return "waiting"
	case t.ActiveRunID != nil || len(t.PendingBackgroundTasks) > 0:
		return "working"
	}
	return "complete"
}

// Read the unfiltered shell. No prompt, transcript, attachment or credential
// needs to be copied to a separate history database.
func (d *daemon) quick(ctx context.Context, promote string) []byte {
	scopes := []string{"orchestration:read"}
	if promote != "" {
		scopes = append(scopes, "orchestration:operate")
	}
	api, release, err := d.replyAPI(ctx, scopes...)
	if err != nil {
		return failure(errUnavailable)
	}
	defer release()
	var env struct{ EnvironmentID, ServerVersion string }
	if api.get(ctx, "/.well-known/t3/environment", &env) != nil || env.ServerVersion != "0.1.18" || !routeID.MatchString(env.EnvironmentID) {
		return failure(errUnavailable)
	}
	var shell struct {
		Projects []struct {
			ID, Title, WorkspaceRoot string
			ArchivedAt               *string
		}
		Threads []quickThread
	}
	if api.get(ctx, "/api/orchestration/shell", &shell) != nil {
		return failure(errUnavailable)
	}
	var id, name string
	for _, p := range shell.Projects {
		if p.ArchivedAt == nil && p.WorkspaceRoot == d.work && p.ID != "" {
			if id != "" {
				return failure(errThread)
			}
			id, name = p.ID, p.Title
		}
	}
	entries := []map[string]any{}
	for _, th := range shell.Threads {
		if !th.eligible(id) {
			continue
		}
		if promote != "" {
			if th.ID != promote {
				continue
			}
			if api.quickTag(ctx, th.ID, relatedID(secret(), "promote"), false) != nil {
				return failure(errThread)
			}
			return []byte("{\"promoted\":true}\n")
		}
		entries = append(entries, map[string]any{"threadId": th.ID, "title": strings.TrimSpace(th.Title), "updatedAt": th.UpdatedAt.UnixMilli(), "finished": th.finished(), "state": th.state()})
	}
	if promote != "" {
		return failure(errThread)
	}
	out, err := json.Marshal(map[string]any{"environmentId": env.EnvironmentID, "projectName": name, "chats": entries})
	if err != nil || len(out) >= maxResponse {
		return failure(errThread)
	}
	return append(out, '\n')
}
