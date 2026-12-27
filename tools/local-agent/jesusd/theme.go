package main

import (
	_ "embed"
	"encoding/json"
	"os"
	"path/filepath"
)

// T3 serves the palette from its own theme directory. The local web client
// applies a server default once per generation. Don't set a moving timestamp,
// which would keep overriding later choices made on the phone.
//
//go:embed jesusos.json
var phoneTheme []byte

// seedTheme runs before the server starts. Leave existing collections, explicit
// choices (including a reset) and paths we don't own alone. An optional theme
// must never prevent access to a conversation.
func seedTheme(state string, values map[string]json.RawMessage) bool {
	for _, key := range []string{"defaultTheme", "defaultThemeSetAt", "defaultAppearance", "defaultAppearanceSetAt"} {
		if _, selected := values[key]; selected {
			return false
		}
	}
	dir := filepath.Join(state, "themes")
	if err := os.Mkdir(dir, 0o700); err != nil && !os.IsExist(err) || !private(dir) {
		return false
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 0 {
		return false
	}
	f, err := os.OpenFile(filepath.Join(dir, "jesusos.json"), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return false
	}
	_, err = f.Write(phoneTheme)
	if f.Close() != nil || err != nil {
		return false
	}
	values["defaultTheme"] = json.RawMessage(`"jesusos"`)
	values["defaultAppearance"] = json.RawMessage(`"system"`)
	return true
}
