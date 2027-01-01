// System mode reads and changes a fixed list of Android settings for an ordinary chat.
// It shares the signed controller's peer check but nothing of Phone Use: there is no
// grant, screen or run, and it works with Phone Use off and any app in front.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

const (
	systemEndpoint = "@org.jesusos.system.v1"
	systemWait     = 50 * time.Second // For one call, with the calls ahead of it.
	systemReply    = 45 * time.Second // The user may be asked first, for up to 38 seconds.
	maxSetting     = 1_000_000        // Android knows the real range and clamps to it.
)

var (
	settingNames = []string{"brightness", "media_volume"}
	// Modes and error codes are words, so a reply cannot carry other text to the model.
	word = regexp.MustCompile(`^[a-z_]{1,20}$`)
)

// Android changed nothing if it answers with one of these codes. The only other one is
// unverified: the value did not move, as when Android ignores a volume change from the
// background without an error.
var settingErrors = map[string]string{
	"invalid":     "Android refused the request as invalid.",
	"locked":      "The owner has not unlocked the phone since it started, or another user is active. Ask the owner to unlock it.",
	"denied":      "Android does not allow the settings service to change this. Ask the user to check the Modify system settings access of Phone Use.",
	"adaptive":    "Adaptive brightness is on, so Android did not take a fixed value. Tell the user. Only they can turn adaptive brightness off.",
	"fixed":       "The current audio output or device has no adjustable level.",
	"refused":     "The user was asked and said no. Do not ask for it again unless they bring it up.",
	"unanswered":  "The user was asked on the phone but did not answer.",
	"unavailable": "Android could not read this setting.",
}

const (
	systemInstructions = "Use system_get and system_set for the phone's media volume and screen brightness. They work in the background, whatever app is open and with Phone Use off, so never start a phone task or use a shell for these two settings. Change one only when the user asks for it. " + settingUnits + " " + settingHonesty
	settingUnits       = "Values are raw Android units between min and max, which differ between phones and audio outputs. For a percentage or a relative change, call system_get first and calculate from its value and range. Brightness units are not positions of Android's brightness slider, which is not linear, so do not claim a slider percentage."
	settingHonesty     = "Report the value that Android returned, never the one you asked for, and mention any note. If a call fails, say so."
)

func systemTools() []object {
	setting := object{"type": "string", "enum": settingNames, "description": "brightness is the screen brightness. media_volume is the volume of music, video and games, not of calls, rings or alarms."}
	return []object{{
		"name":        "system_get",
		"title":       "Read a phone setting",
		"description": "Read the current media volume or screen brightness from Android, without changing anything. Returns JSON {setting, value, min, max, mode}. mode is manual or adaptive for brightness, and normal, muted or fixed for media_volume. " + settingUnits,
		"inputSchema": schema(object{"setting": setting}, "setting"),
		"annotations": object{"readOnlyHint": true, "openWorldHint": false},
	}, {
		"name":        "system_set",
		"title":       "Change a phone setting",
		"description": "Set the media volume or screen brightness, only when the user asks for it. Android applies the value, reads it back and returns JSON {setting, requested, value, min, max, mode, clamped, note}. value is what Android reports after the change. clamped means requested was outside the range. Adaptive brightness is never switched on or off. If the user wants to be asked first, the phone asks them by itself and the call waits for the answer, so do not ask in chat as well. " + settingUnits + " " + settingHonesty,
		"inputSchema": schema(object{
			"setting": setting,
			"value":   integer(-maxSetting, maxSetting, "The new absolute level in raw Android units. Android limits it to min..max."),
		}, "setting", "value"),
		"annotations": object{"readOnlyHint": false, "destructiveHint": false, "idempotentHint": true, "openWorldHint": false},
	}}
}

// settingRequest is one checked tool call. value is nil for a read.
type settingRequest struct {
	Op      string `json:"op"`
	Setting string `json:"setting"`
	Value   *int   `json:"value,omitempty"`
}

func settingFrom(tool string, raw json.RawMessage) (request settingRequest, complaint string) {
	var args object
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.UseNumber()
	valid := len(raw) > 0 && decoder.Decode(&args) == nil
	name, _ := args["setting"].(string)
	valid = valid && slices.Contains(settingNames, name)
	names := strings.Join(settingNames, " or ")
	if tool == "system_get" {
		if !valid || len(args) != 1 {
			return request, "system_get takes exactly one field, setting: " + names + "."
		}
		return settingRequest{Op: "get", Setting: name}, ""
	}
	number, _ := args["value"].(json.Number)
	value, err := strconv.Atoi(number.String())
	if !valid || len(args) != 2 || err != nil || value < -maxSetting || value > maxSetting {
		return request, "system_set takes exactly these valid fields: setting (" + names + ") and value (an integer)."
	}
	return settingRequest{Op: "set", Setting: name, Value: &value}, ""
}

// unconfirmed tells the model what is known after a request without a usable answer.
func (r settingRequest) unconfirmed() object {
	if r.Value == nil {
		return fail("Android gave no valid answer. The value is unknown and nothing was changed.")
	}
	return fail("The outcome is unknown: Android did not confirm the change, but it may have happened. Do not repeat it. Call system_get to check, and tell the user what it returns.")
}

// resultFrom copies only the fields in the contract, and only if they make sense.
func (r settingRequest) resultFrom(raw json.RawMessage) object {
	var reply struct {
		OK      *bool
		Error   string
		Setting string
		Value   *int
		Min     *int
		Max     *int
		Mode    string
	}
	if json.Unmarshal(raw, &reply) != nil || reply.OK == nil {
		return r.unconfirmed()
	}
	if !*reply.OK {
		if reply.Error == "unverified" && r.Value != nil {
			return fail("The change did not take effect as requested: Android wrote it, but the value it read back did not follow. Something may still have changed. Do not repeat it. Call system_get and tell the user the actual value.")
		}
		message, known := settingErrors[reply.Error]
		if !known {
			return r.unconfirmed()
		}
		return fail(message + " Nothing was changed.")
	}
	if reply.Setting != r.Setting || reply.Value == nil || reply.Min == nil || reply.Max == nil ||
		*reply.Min > *reply.Value || *reply.Value > *reply.Max || !word.MatchString(reply.Mode) {
		return r.unconfirmed()
	}
	result := struct {
		Setting   string `json:"setting"`
		Requested *int   `json:"requested,omitempty"`
		Value     int    `json:"value"`
		Min       int    `json:"min"`
		Max       int    `json:"max"`
		Mode      string `json:"mode"`
		Clamped   bool   `json:"clamped,omitempty"`
		Note      string `json:"note,omitempty"`
	}{Setting: r.Setting, Requested: r.Value, Value: *reply.Value, Min: *reply.Min, Max: *reply.Max, Mode: reply.Mode}
	var notes []string
	if r.Value != nil {
		nearest := min(max(*r.Value, result.Min), result.Max)
		if result.Clamped = nearest != *r.Value; result.Clamped {
			notes = append(notes, "The requested value is outside the range, so Android was limited to "+strconv.Itoa(nearest)+".")
		}
		if result.Value != nearest {
			notes = append(notes, "Android reports "+strconv.Itoa(result.Value)+" instead of "+strconv.Itoa(nearest)+", so the change did not fully apply.")
		}
	}
	switch result.Mode {
	case "adaptive":
		notes = append(notes, "Adaptive brightness is on, so Android can change the value again by itself.")
	case "muted":
		notes = append(notes, "Media volume is muted.")
	case "fixed":
		notes = append(notes, "This audio output has a fixed volume.")
	}
	result.Note = strings.Join(notes, " ")
	data, _ := encode(result)
	return say(string(data))
}

// system runs the calls of a chat one after another, in the order they came.
type system struct {
	// exchange also reports whether Android may have received the request.
	exchange func(ctx context.Context, request json.RawMessage) (raw json.RawMessage, sent bool, err error)
	wait     time.Duration
	active   map[*call]bool // Guarded by server.mu.
	last     chan struct{}  // Closed once the latest call is over. Only the reader uses this field.
}

func newSystem(address string, uid uint32) *system {
	return &system{wait: systemWait, active: map[*call]bool{},
		exchange: func(ctx context.Context, request json.RawMessage) (json.RawMessage, bool, error) {
			return exchange(ctx, address, uid, request, systemReply, 4<<10)
		}}
}

func (y *system) perform(ctx context.Context, r settingRequest) object {
	request, _ := encode(r)
	raw, sent, err := y.exchange(ctx, request)
	if err != nil && !sent {
		return fail("The phone's settings service cannot be reached. Nothing was changed.")
	}
	if err != nil {
		return r.unconfirmed()
	}
	return r.resultFrom(raw)
}

func (s *server) callSystem(id json.RawMessage, tool string, args json.RawMessage) {
	request, complaint := settingFrom(tool, args)
	if complaint != "" {
		s.send(id, fail(complaint+" Nothing was sent."), nil)
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), s.system.wait)
	mine := &call{id: string(id), cancel: cancel}
	s.mu.Lock()
	s.system.active[mine] = true
	s.mu.Unlock()
	before, done := s.system.last, make(chan struct{})
	s.system.last = done
	s.calls.Go(func() {
		defer close(done)
		defer cancel()
		if before != nil {
			<-before
		}
		result := s.system.perform(ctx, request)
		s.mu.Lock()
		delete(s.system.active, mine)
		cancelled := mine.cancelled
		s.mu.Unlock()
		if !cancelled {
			s.send(id, result, nil)
		}
	})
}

// cancelSystem stops a call that is still waiting. One that Android already has may
// still take effect.
func (s *server) cancelSystem(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for active := range s.system.active {
		if active.id == id {
			active.cancelled = true
			active.cancel()
		}
	}
}

// systemMode reports whether the launcher asked for system mode, and returns the
// options that select the controller.
func systemMode(args []string) ([]string, bool) {
	if n := len(args); n > 0 && args[n-1] == "--system" {
		return args[:n-1], true
	}
	return args, false
}
