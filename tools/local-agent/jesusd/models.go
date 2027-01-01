package main

import (
	"context"
	"encoding/json"
	"errors"
	"regexp"
	"slices"
	"time"
)

// Only stable routing identifiers cross the Android boundary. Never expose the
// full server config (account, environment, filesystem or provider settings).
type cardModel struct {
	InstanceID string        `json:"instanceId"`
	Model      string        `json:"model"`
	Options    *modelOptions `json:"options,omitempty"`
}

type modelOptions struct {
	ReasoningEffort string `json:"reasoningEffort"`
}

type catalogModel struct {
	InstanceID string   `json:"instanceId"`
	Model      string   `json:"model"`
	Efforts    []string `json:"efforts"`
}

var modelID = regexp.MustCompile(`^[a-zA-Z0-9_][a-zA-Z0-9_.:/+@-]{0,191}$`)
var effortID = regexp.MustCompile(`^[a-zA-Z0-9_][a-zA-Z0-9_-]{0,31}$`)
var modelUnavailable = errors.New("model unavailable")

func (m cardModel) valid() bool {
	return routeID.MatchString(m.InstanceID) && modelID.MatchString(m.Model) &&
		(m.Options == nil || effortID.MatchString(m.Options.ReasoningEffort))
}

type modelList []catalogModel

func (l modelList) supports(m cardModel) bool {
	return slices.ContainsFunc(l, func(item catalogModel) bool {
		return item.InstanceID == m.InstanceID && item.Model == m.Model &&
			(m.Options == nil || slices.Contains(item.Efforts, m.Options.ReasoningEffort))
	})
}

func (l *modelList) add(provider, slug string, values []string) {
	m := cardModel{InstanceID: provider, Model: slug}
	if len(*l) >= 256 || !m.valid() || l.supports(m) {
		return
	}
	efforts := []string{}
	for _, id := range values {
		if len(efforts) < 32 && effortID.MatchString(id) && !slices.Contains(efforts, id) {
			efforts = append(efforts, id)
		}
	}
	*l = append(*l, catalogModel{provider, slug, efforts})
}

type modelConfig struct {
	Providers []struct {
		Driver, InstanceID, Status, Availability string
		Enabled, Installed, ModelsRetained       bool
		Auth                                     struct{ Status string }
		SupportedRuntimeModes                    []string
		Models                                   []struct {
			Slug         string
			IsLegacy     bool
			Capabilities struct {
				OptionDescriptors []struct {
					ID, Type string
					Options  []struct{ ID string }
				}
			}
		}
	}
	Settings struct {
		ProviderModelPreferences map[string]struct{ HiddenModels []string }
	}
}

// choices lists the models that can work in a new chat on this phone.
func (config modelConfig) choices() modelList {
	list := modelList{}
	for _, p := range config.Providers {
		if !p.Enabled || !p.Installed || p.ModelsRetained || p.Availability == "unavailable" ||
			(p.Status != "ready" && p.Status != "warning") || p.Auth.Status == "unauthenticated" ||
			len(p.SupportedRuntimeModes) > 0 && !slices.Contains(p.SupportedRuntimeModes, fullAccess) {
			continue
		}
		hidden := config.Settings.ProviderModelPreferences[p.InstanceID].HiddenModels
		for _, m := range p.Models {
			if !m.IsLegacy && !slices.Contains(hidden, m.Slug) {
				var efforts []string
				for _, option := range m.Capabilities.OptionDescriptors {
					if option.ID == "reasoningEffort" && option.Type == "select" {
						for _, value := range option.Options {
							efforts = append(efforts, value.ID)
						}
					}
				}
				list.add(p.InstanceID, m.Slug, efforts)
			}
		}
	}
	return list
}

// A snapshot can predate sign-in or a working network. Reloading the
// settings screen alone just reads the same cached provider failure.
func (config modelConfig) needsRefresh() bool {
	for _, p := range config.Providers {
		if p.InstanceID == "codex" && p.Driver == "codex" && p.Enabled &&
			(len(p.SupportedRuntimeModes) == 0 || slices.Contains(p.SupportedRuntimeModes, fullAccess)) {
			return len(p.Models) == 0 || p.ModelsRetained || !p.Installed ||
				p.Auth.Status == "unauthenticated" || p.Availability == "unavailable" ||
				(p.Status != "ready" && p.Status != "warning")
		}
	}
	return false
}

func (a *replyAPI) models(ctx context.Context) modelList {
	return localModels(ctx, a.call)
}

// Both the picker and creation check use the same scoped refresh. Re-read
// settings afterwards so hidden models and disabled providers stay excluded.
func localModels(ctx context.Context, call func(context.Context, string, any, any) error) modelList {
	var config modelConfig
	if call(ctx, "server.getConfig", map[string]any{}, &config) != nil {
		return nil
	}
	if !config.needsRefresh() {
		return config.choices()
	}
	refresh, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	if call(refresh, "server.refreshProviders", map[string]any{"instanceId": "codex", "fresh": true, "refreshModels": true}, nil) != nil {
		return config.choices()
	}
	var updated modelConfig
	if call(ctx, "server.getConfig", map[string]any{}, &updated) != nil {
		return nil
	}
	return updated.choices()
}

func (p *peerMCP) models(ctx context.Context, env, access string) modelList {
	var capabilities struct {
		Providers []struct {
			ProviderInstanceID string
			CanRunChildTask    bool
			RuntimeModes       []string
			Models             []struct {
				ID      string
				Options []struct {
					ID     string
					Values []any
				}
			}
		}
	}
	if p.call(ctx, env, "orchestrator_capabilities", map[string]any{}, &capabilities) != nil {
		return nil
	}
	list := modelList{}
	for _, provider := range capabilities.Providers {
		if !provider.CanRunChildTask || len(provider.RuntimeModes) > 0 && !slices.Contains(provider.RuntimeModes, access) {
			continue
		}
		for _, m := range provider.Models {
			var efforts []string
			for _, option := range m.Options {
				if option.ID == "reasoningEffort" {
					for _, value := range option.Values {
						if id, ok := value.(string); ok {
							efforts = append(efforts, id)
						}
					}
				}
			}
			list.add(provider.ProviderInstanceID, m.ID, efforts)
		}
	}
	return list
}

// The caller cannot nominate a destination. Echo the selection id so the
// picker can reject a result that raced with unlinking or changing projects.
func (d *daemon) models(ctx context.Context, linked bool) []byte {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	api, release, err := d.replyAPI(ctx, "orchestration:read")
	if err != nil {
		return failure(errUnavailable)
	}
	defer release()
	var list modelList
	routeID := ""
	if linked {
		s, route := d.peers.snapshot()
		if route == nil || s.Removing || s.ProjectID == "" || s.RouteID == "" || route.lifetime.Err() != nil {
			return failure(errUnavailable)
		}
		stop := context.AfterFunc(route.lifetime, cancel)
		defer stop()
		bridge, err := api.bridge(ctx, s.Grant)
		if err != nil {
			return failure(errUnavailable)
		}
		defer bridge.close()
		list = bridge.models(ctx, s.EnvironmentID, s.mode())
		if now, active := d.peers.snapshot(); active != route || now.Removing || now.RouteID != s.RouteID {
			return failure(errUnavailable)
		}
		routeID = s.RouteID
	} else {
		list = api.models(ctx)
	}
	if list == nil {
		return failure(errUnavailable)
	}
	data, _ := json.Marshal(map[string]any{"routeId": routeID, "models": list})
	return append(data, '\n')
}

func (r cardRequest) creationModel(project json.RawMessage) any {
	if r.ModelSelection != nil {
		return *r.ModelSelection
	}
	if len(project) == 0 || string(project) == "null" {
		return cardModel{InstanceID: "codex", Model: "gpt-6.3-astra"}
	}
	return project
}
