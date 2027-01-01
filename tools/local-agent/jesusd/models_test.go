package main

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"
	"time"
)

var alternate = cardModel{"codex", "studio-vision", &modelOptions{"high"}}

func fixtureModel(t *testing.T, d *daemon, route string) *cardModel {
	t.Helper()
	var result struct {
		Models         modelList
		RouteID, Error string
	}
	for attempt := 0; attempt < 4; attempt++ {
		raw := d.models(context.Background(), route != "")
		if json.Unmarshal(raw, &result) == nil && result.RouteID == route && result.Models.supports(alternate) {
			return &alternate
		}
		time.Sleep(500 * time.Millisecond)
	}
	t.Fatalf("fixture model missing: error=%s choices=%v", result.Error, result.Models)
	return nil
}

// checkAccess reads the mode of a thread from T3, and what the provider's turns got by it.
func checkAccess(t *testing.T, d *daemon, id, mode string, turns ...string) {
	t.Helper()
	api, release, err := d.replyAPI(t.Context(), "orchestration:read")
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	var shell struct {
		Threads []struct{ ID, RuntimeMode string }
	}
	if err := api.get(t.Context(), "/api/orchestration/shell", &shell); err != nil {
		t.Fatal(err)
	}
	if !slices.ContainsFunc(shell.Threads, func(th struct{ ID, RuntimeMode string }) bool { return th.ID == id && th.RuntimeMode == mode }) {
		t.Fatalf("want %s: %+v", mode, shell.Threads)
	}
	// T3's setting stays as it was, whatever the thread got.
	data, err := os.ReadFile(filepath.Join(d.base, "userdata/settings.json"))
	if err != nil || !strings.Contains(strings.ReplaceAll(string(data), " ", ""), `"defaultRuntimeMode":"approval-required"`) {
		t.Fatal("T3's default mode changed", err)
	}
	data, err = os.ReadFile(filepath.Join(d.home, ".codex/fixture/access.jsonl"))
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for line := range strings.Lines(string(data)) {
		var row struct{ Approval, Sandbox string }
		if err := json.Unmarshal([]byte(line), &row); err != nil {
			t.Fatal(err)
		}
		got = append(got, row.Approval+"/"+row.Sandbox)
	}
	if len(turns) > 0 && !slices.Equal(got, turns) {
		t.Fatal("provider turns", got)
	}
}

func checkModel(t *testing.T, d *daemon, id string) {
	t.Helper()
	ctx := context.Background()
	api, release, err := d.replyAPI(ctx, "orchestration:read")
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	var shell struct {
		Threads []struct {
			ID             string
			ModelSelection struct {
				InstanceID, Model string
				Options           []struct {
					ID    string
					Value any
				}
			}
		}
	}
	if err := api.get(ctx, "/api/orchestration/shell", &shell); err != nil {
		t.Fatal(err)
	}
	for _, th := range shell.Threads {
		selection := th.ModelSelection
		if th.ID == id && selection.InstanceID == alternate.InstanceID && selection.Model == alternate.Model {
			for _, option := range selection.Options {
				if option.ID == "reasoningEffort" && option.Value == alternate.Options.ReasoningEffort {
					return
				}
			}
		}
	}
	t.Fatalf("missing selected model on fixture thread: %+v", shell.Threads)
}

func TestCardModelSelection(t *testing.T) {
	r := testCard()
	project := json.RawMessage(`{"instanceId":"studio","model":"v2","options":{"speed":"fast"}}`)
	if !slices.Equal(r.creationModel(project).(json.RawMessage), project) || r.creationModel(nil) != (cardModel{"codex", "gpt-6.3-astra", nil}) {
		t.Fatal("changed default")
	}
	r.ModelSelection = &alternate
	parsed, ok := parseReply(cardLine(t, r))
	if !ok || !reflect.DeepEqual(parsed.creationModel(project), alternate) {
		t.Fatal("explicit choice lost")
	}
	r.ThreadID = "existing"
	if _, ok := parseReply(cardLine(t, r)); ok {
		t.Fatal("follow-up changed model")
	}
	if _, ok := parseReply(cardLine(t, cardRequest{Attach: true, ThreadID: "existing", EnvironmentID: "local", ModelSelection: &alternate})); ok {
		t.Fatal("attach changed model")
	}
	r.ThreadID = ""
	for _, bad := range []cardModel{{"", "ok", nil}, {"abc", "", nil}, {"a|b", "ok", nil}, {"p", "bad\nslug", nil}, {"p", "ok", &modelOptions{}}, {"p", "ok", &modelOptions{"bad|effort"}}} {
		r.ModelSelection = &bad
		if _, ok := parseReply(cardLine(t, r)); ok {
			t.Fatal("accepted invalid choice")
		}
	}
}

func TestModelCatalog(t *testing.T) {
	var config modelConfig
	if err := json.Unmarshal([]byte(`{"providers":[
 {"instanceId":"x","enabled":true,"installed":true,"status":"ready","models":[{"slug":"ok"},{"slug":"ok"},{"slug":"hidden"},{"slug":"old","isLegacy":true},{"slug":"a|b"}]},
 {"instanceId":"y","enabled":true,"installed":true,"status":"ready","auth":{"status":"unauthenticated"},"models":[{"slug":"bad"}]},
 {"instanceId":"z","enabled":true,"installed":true,"status":"warning","supportedRuntimeModes":["approval-required"],"models":[{"slug":"limited"}]}
 ],"settings":{"providerModelPreferences":{"x":{"hiddenModels":["hidden"]}}}}`), &config); err != nil {
		t.Fatal(err)
	}
	if got := config.choices(); !reflect.DeepEqual(got, modelList{{"x", "ok", []string{}}}) {
		t.Fatal(got)
	}
}

func TestReasoningCatalog(t *testing.T) {
	var config modelConfig
	if err := json.Unmarshal([]byte(`{"providers":[{"instanceId":"x","enabled":true,"installed":true,"status":"ready","models":[
      {"slug":"vision","capabilities":{"optionDescriptors":[
        {"id":"serviceTier","type":"select","options":[{"id":"fast"}]},
        {"id":"reasoningEffort","type":"select","options":[{"id":"low"},{"id":"high"},{"id":"high"},{"id":"bad|id"}]}]}},
      {"slug":"basic"}
    ]}]}`), &config); err != nil {
		t.Fatal(err)
	}
	list := config.choices()
	if !reflect.DeepEqual(list, modelList{{"x", "vision", []string{"low", "high"}}, {"x", "basic", []string{}}}) {
		t.Fatal(list)
	}
	for _, c := range []struct {
		model, effort string
		want          bool
	}{
		{"vision", "high", true}, {"vision", "fast", false}, {"basic", "low", false}, {"vision", "other", false},
	} {
		if list.supports(cardModel{"x", c.model, &modelOptions{c.effort}}) != c.want {
			t.Errorf("wrong availability for %v", c)
		}
	}
	legacy := cardModel{"x", "vision", nil}
	if data, err := json.Marshal(legacy); err != nil || string(data) != `{"instanceId":"x","model":"vision"}` || !list.supports(legacy) {
		t.Fatal("model default must omit options")
	}
}

func TestLinkedReasoningCatalog(t *testing.T) {
	f, peer := openFakePeer(t)
	defer peer.close()
	f.tool = map[string]any{"providers": []any{map[string]any{
		"providerInstanceId": "studio", "canRunChildTask": true, "runtimeModes": []string{fullAccess},
		"models": []any{map[string]any{"id": "vision", "options": []any{
			map[string]any{"id": "reasoningEffort", "values": []any{"medium", true, "max", "medium", "invalid/id"}},
			map[string]any{"id": "serviceTier", "values": []string{"premium"}},
		}}},
	}}}
	got := peer.models(t.Context(), "studio", fullAccess)
	if !reflect.DeepEqual(got, modelList{{"studio", "vision", []string{"medium", "max"}}}) {
		t.Fatal(got)
	}
	if got := peer.models(t.Context(), "studio", peerAccess); len(got) != 0 {
		t.Fatal("offered a model that can't work with this access", got)
	}
}

func TestLocalModelRefresh(t *testing.T) {
	const prefix = `{"providers":[{"driver":"codex","instanceId":"codex","installed":true,`
	const failed = prefix + `"enabled":true,"status":"error","models":[]}]}`
	const empty = prefix + `"enabled":true,"status":"ready","models":[]}]}`
	const ready = prefix + `"enabled":true,"status":"ready","models":[{"slug":"active"},{"slug":"hidden"}]}],
	"settings":{"providerModelPreferences":{"codex":{"hiddenModels":["hidden"]}}}}`
	for _, tc := range []struct {
		name, first, next string
		calls, count      int
	}{
		{"cached failure after login", failed, ready, 3, 1},
		{"empty at startup", empty, ready, 3, 1},
		{"still empty", failed, failed, 3, 0},
		{"refresh failed", failed, "", 2, 0},
		{"already ready", ready, "", 1, 1},
		{"disabled", prefix + `"enabled":false}]}`, "", 1, 0},
		{"mode unavailable", prefix + `"enabled":true,"supportedRuntimeModes":["approval-required"]}]}`, "", 1, 0},
		{"other provider", `{"providers":[{"instanceId":"other","enabled":true}]}`, "", 1, 0},
	} {
		t.Run(tc.name, func(t *testing.T) {
			calls := 0
			list := localModels(t.Context(), func(ctx context.Context, tag string, args, result any) error {
				calls++
				if calls == 2 {
					values := args.(map[string]any)
					if _, bounded := ctx.Deadline(); !bounded || tag != "server.refreshProviders" || len(values) != 3 || values["instanceId"] != "codex" || values["fresh"] != true || values["refreshModels"] != true {
						t.Fatal("expected one bounded provider refresh", tag, args)
					}
					if tc.next == "" {
						return disconnected
					}
					return nil
				}
				if tag != "server.getConfig" || calls > 3 {
					t.Fatal("unexpected RPC", tag)
				}
				if calls == 1 {
					return json.Unmarshal([]byte(tc.first), result)
				}
				return json.Unmarshal([]byte(tc.next), result)
			})
			if calls != tc.calls || list == nil || len(list) != tc.count || len(list) > 0 && !list.supports(cardModel{"codex", "active", nil}) {
				t.Fatalf("calls=%d choices=%v", calls, list)
			}
		})
	}
}
