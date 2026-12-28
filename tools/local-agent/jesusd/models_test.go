package main

import (
	"context"
	"encoding/json"
	"slices"
	"testing"
	"time"
)

var alternate = cardModel{"codex", "studio-vision"}

func fixtureModel(t *testing.T, d *daemon, route string) *cardModel {
	t.Helper()
	var result struct {
		Models         modelList
		RouteID, Error string
	}
	for attempt := 0; attempt < 4; attempt++ {
		raw := d.models(context.Background(), route != "")
		if json.Unmarshal(raw, &result) == nil && result.RouteID == route && slices.Contains(result.Models, alternate) {
			return &alternate
		}
		time.Sleep(500 * time.Millisecond)
	}
	t.Fatalf("fixture model missing: error=%s choices=%v", result.Error, result.Models)
	return nil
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
			ModelSelection cardModel
		}
	}
	if err := api.get(ctx, "/api/orchestration/shell", &shell); err != nil {
		t.Fatal(err)
	}
	for _, th := range shell.Threads {
		if th.ID == id && th.ModelSelection == alternate {
			return
		}
	}
	t.Fatalf("missing selected model on fixture thread: %+v", shell.Threads)
}

func TestCardModelSelection(t *testing.T) {
	r := testCard()
	project := json.RawMessage(`{"instanceId":"studio","model":"v2","options":{"speed":"fast"}}`)
	if !slices.Equal(r.creationModel(project).(json.RawMessage), project) || r.creationModel(nil) != (cardModel{"codex", "gpt-6.3-astra"}) {
		t.Fatal("changed default")
	}
	r.ModelSelection = &alternate
	parsed, ok := parseReply(cardLine(t, r))
	if !ok || parsed.creationModel(project) != alternate {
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
	for _, bad := range []cardModel{{"", "ok"}, {"abc", ""}, {"a|b", "ok"}, {"p", "bad\nslug"}} {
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
 {"instanceId":"z","enabled":true,"installed":true,"status":"warning","supportedRuntimeModes":["full-access"],"models":[{"slug":"unsafe"}]}
 ],"settings":{"providerModelPreferences":{"x":{"hiddenModels":["hidden"]}}}}`), &config); err != nil {
		t.Fatal(err)
	}
	if got := config.choices(); !slices.Equal(got, modelList{{"x", "ok"}}) {
		t.Fatal(got)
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
		{"mode unavailable", prefix + `"enabled":true,"supportedRuntimeModes":["full-access"]}]}`, "", 1, 0},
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
			if calls != tc.calls || list == nil || len(list) != tc.count || len(list) > 0 && list[0] != (cardModel{"codex", "active"}) {
				t.Fatalf("calls=%d choices=%v", calls, list)
			}
		})
	}
}
