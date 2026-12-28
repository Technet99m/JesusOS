package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestThemeOnExistingPhone(t *testing.T) {
	home := scratch(t)
	state := filepath.Join(home, "t3/userdata")
	if err := os.MkdirAll(state, 0700); err != nil {
		t.Fatal(err)
	}
	settings := filepath.Join(state, "settings.json")
	if err := os.WriteFile(settings, []byte(`{"defaultRuntimeMode":"full-access","custom":{"keep":true}}`), 0600); err != nil {
		t.Fatal(err)
	}
	d := &daemon{}
	if err := d.prepare(home); err != nil {
		t.Fatal(err)
	}
	theme := filepath.Join(state, "themes/jesusos.json")
	data, err := os.ReadFile(theme)
	if err != nil || !bytes.Equal(data, phoneTheme) {
		t.Fatalf("missing phone theme: %v", err)
	}
	var spec struct {
		Name, Appearance string
		Colors           map[string]string
		Variants         map[string]map[string]string
	}
	if json.Unmarshal(data, &spec) != nil || spec.Name != "JesusOS" || spec.Appearance != "dark" || spec.Colors["canvas"] != "#191724" || spec.Variants["light"]["canvas"] == "" {
		t.Fatal("expected light and dark themes")
	}
	if got, err := os.ReadFile(settings); err != nil || string(got) != `{"custom":{"keep":true},"defaultAppearance":"system","defaultRuntimeMode":"full-access","defaultTheme":"jesusos","hiddenThreadTags":["jesusos-quick-chat"],"hideTaggedThreads":true}` {
		t.Fatalf("settings: %s, %v", got, err)
	}
	if err := os.WriteFile(theme, []byte("edited"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, saved := range []string{`{"defaultRuntimeMode":"approval-required"}`, `{"defaultTheme":"custom","defaultRuntimeMode":"approval-required"}`} {
		if err := os.WriteFile(settings, []byte(saved), 0600); err != nil {
			t.Fatal(err)
		}
		if err := d.prepare(home); err != nil {
			t.Fatal(err)
		}
		if got, _ := os.ReadFile(settings); string(got) != saved {
			t.Fatal("changed user preferences")
		}
		if got, _ := os.ReadFile(theme); string(got) != "edited" {
			t.Fatal("changed user file")
		}
	}
}

func TestThemeSkipsExistingPreferencesAndLinks(t *testing.T) {
	for _, key := range []string{"defaultTheme", "defaultAppearance", "defaultThemeSetAt", "defaultAppearanceSetAt"} {
		state := scratch(t)
		values := map[string]json.RawMessage{key: json.RawMessage(`""`)}
		if seedTheme(state, values) || len(values) != 1 {
			t.Fatal(key)
		}
		if _, err := os.Stat(filepath.Join(state, "themes")); !os.IsNotExist(err) {
			t.Fatal("touched theme directory")
		}
	}
	state, other := scratch(t), scratch(t)
	if err := os.Symlink(other, filepath.Join(state, "themes")); err != nil {
		t.Fatal(err)
	}
	if seedTheme(state, map[string]json.RawMessage{}) {
		t.Fatal("followed a link")
	}
	if entries, err := os.ReadDir(other); err != nil || len(entries) != 0 {
		t.Fatal("wrote outside the home")
	}
}
