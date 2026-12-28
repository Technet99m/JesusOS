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
