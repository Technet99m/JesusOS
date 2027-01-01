// System mode reads and changes a fixed list of Android settings for an ordinary chat.
// It shares the signed controller's peer check but nothing of Phone Use: there is no
// grant, screen or run, and it works with Phone Use off and any app in front.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const (
	systemEndpoint = "@org.jesusos.system.v1"
	systemWait     = 12 * time.Second // For one call, with the calls ahead of it.
	systemReply    = 8 * time.Second  // Android waits up to 3 seconds for a radio.
	maxSetting     = 1_000_000        // Android knows the real range and clamps to it.
)

// Modes and error codes are words, so a reply cannot carry other text to the model.
var word = regexp.MustCompile(`^[a-z_]{1,20}$`)

// setting describes one entry of the closed list. All of them are ordinary and reversible.
// Android asks the owner for nothing here, so a setting that affects security, privacy,
// accounts or apps must go through the approval tool instead.
type setting struct {
	name, about string
	choices     int    // The only values are 0 to choices-1. Zero for a level, which Android clamps.
	consent     string // What device_run consent.open calls the access that Android may ask for.
	readOnly    bool
}

const (
	nearby  = "bluetooth"
	disturb = "do_not_disturb"
)

// Android turns Do Not Disturb off when an app picks an audible ringer mode, and on for silent.
const endsDisturb = "Setting ringer_mode to 1 or 2 turns Do Not Disturb off, and 0 turns it on, so tell the user if they did not ask for that."

var controls = []setting{
	{name: "brightness", about: "the screen brightness"},
	{name: "adaptive_brightness", about: "0 off or 1 on. Android then adjusts the brightness by itself", choices: 2},
	{name: "screen_timeout", about: "seconds without a touch until the screen turns off"},
	{name: "auto_rotate", about: "0 off or 1 on. Off keeps the present rotation", choices: 2},
	{name: "screen_rotation", about: "the locked rotation in quarter turns: 0 is the natural one, 1 and 3 are landscape on a phone. Needs auto_rotate off, and an app can still insist on its own", choices: 4},
	{name: "media_volume", about: "the volume of music, video and games"},
	{name: "ring_volume", about: "the volume of incoming calls. 0 means vibrate. Raising it from silent can turn Do Not Disturb off, so tell the user"},
	{name: "notification_volume", about: "the volume of notifications. Fixed at 0 on vibrate, silent or Do Not Disturb"},
	{name: "alarm_volume", about: "the volume of alarms"},
	{name: "call_volume", about: "the volume of the other person in a call"},
	{name: "ringer_mode", about: "0 silent, 1 vibrate or 2 normal. Do Not Disturb also shows as 0. " + strings.TrimSuffix(endsDisturb, "."), choices: 3, consent: disturb},
	{name: "wifi", about: "the Wi-Fi switch, 0 off or 1 on. Turning it off can disconnect this chat", choices: 2},
	{name: "bluetooth", about: "the Bluetooth switch, 0 off or 1 on. Turning it off disconnects headphones, watches and keyboards", choices: 2, consent: nearby},
	{name: "battery_level", about: "the battery charge in percent. Read only", readOnly: true},
	{name: "battery_saver", about: "0 off or 1 on. Read only", readOnly: true},
}

func settingNamed(name string) *setting {
	for i := range controls {
		if controls[i].name == name {
			return &controls[i]
		}
	}
	return nil
}

// settingNames lists what can be read, or only what can be changed.
func settingNames(change bool) (names []string) {
	for _, s := range controls {
		if !change || !s.readOnly {
			names = append(names, s.name)
		}
	}
	return names
}

// Android changed nothing if it answers with one of these codes. The only other one is
// unverified: the value did not move, as when Android ignores a volume change from the
// background without an error.
var settingErrors = map[string]string{
	"invalid":     "Android refused the request as invalid.",
	"locked":      "The owner has not unlocked the phone since it started, or another user is active. Ask the owner to unlock it.",
	"denied":      "Android does not allow the settings service to change this. Ask the user to check the Modify system settings access of Phone Use. A device policy can also block it.",
	"refused":     "Android refused to switch it.",
	"airplane":    "Airplane mode is on, and only the user can change Wi-Fi then. Ask them to do it in Quick Settings.",
	"automatic":   "Auto-rotate is on, so Android would ignore a locked rotation. Set auto_rotate to 0 first if the user wants that.",
	"ringer":      "The phone is on vibrate or silent, which keeps notifications quiet. Ask the user before you set ringer_mode to 2 for this. " + endsDisturb,
	"fixed":       "The current audio output or device has no adjustable level.",
	"read_only":   "Android does not let the settings service change this.",
	"unsupported": "This phone does not have it.",
	"cancelled":   "The call ended before its turn.",
	"unavailable": "Android could not read this setting.",
}

// Missing access that only the user can give, on Android's own page.
var settingConsents = map[string]string{
	nearby:  "Phone Use does not have Android's Nearby devices permission, which turning Bluetooth on or off needs.",
	disturb: "Phone Use does not have Android's Do Not Disturb access, which entering or leaving silent mode needs. Do Not Disturb also shows as silent. " + endsDisturb,
}

const (
	systemInstructions = "Use system_get and system_set for the phone's sound, screen, Wi-Fi and Bluetooth switches and battery. They work in the background, whatever app is open and with Phone Use off, so never start a phone task or use a shell for a setting in their list. Change one only when the user asks for it. The user is not asked again, so do not ask for a confirmation either. They cannot pair a device, join or edit a network, or open Android's settings. " + settingUnits + " " + settingHonesty
	settingUnits       = "Set integers between min and max. Volumes and brightness are raw Android units, whose range differs between phones and audio outputs. For a percentage or a relative change, call system_get first and calculate from its value and range. Brightness units are not positions of Android's brightness slider, which is not linear, so do not claim a slider percentage."
	settingHonesty     = "Report the value that Android returned, never the one you asked for, and mention any note. If a call fails, say so."
)

func systemTools() []object {
	about := func(change bool) object {
		var lines []string
		for _, s := range controls {
			if !change || !s.readOnly {
				lines = append(lines, s.name+": "+s.about+".")
			}
		}
		return object{"type": "string", "enum": settingNames(change), "description": strings.Join(lines, " ")}
	}
	return []object{{
		"name":        "system_get",
		"title":       "Read a phone setting",
		"description": "Read one setting or the battery from Android, without changing anything. Returns JSON {setting, value, min, max, mode, note}. min and max limit what can be set, and the present value can lie outside them. mode says more about the value, such as adaptive, muted, charging or turning_on. " + settingUnits,
		"inputSchema": schema(object{"setting": about(false)}, "setting"),
		"annotations": object{"readOnlyHint": true, "openWorldHint": false},
	}, {
		"name":        "system_set",
		"title":       "Change a phone setting",
		"description": "Change one setting, only when the user asks for it. Android applies the value, reads it back and returns JSON {setting, requested, value, min, max, mode, clamped, note}. value is what Android reports after the change. clamped means requested was outside the range. Setting brightness never switches adaptive brightness. Wi-Fi and Bluetooth need a moment: mode turning_on or turning_off means that Android is not done. " + settingUnits + " " + settingHonesty,
		"inputSchema": schema(object{
			"setting": about(true),
			"value":   integer(-maxSetting, maxSetting, "The new absolute value. Android limits a level to min..max."),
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
	known := settingNamed(name)
	change := tool == "system_set"
	valid = valid && known != nil && !(change && known.readOnly)
	names := strings.Join(settingNames(change), ", ")
	if !change {
		if !valid || len(args) != 1 {
			return request, "system_get takes exactly one field, setting, which is one of " + names + "."
		}
		return settingRequest{Op: "get", Setting: name}, ""
	}
	number, _ := args["value"].(json.Number)
	value, err := strconv.Atoi(number.String())
	if !valid || len(args) != 2 || err != nil || value < -maxSetting || value > maxSetting {
		return request, "system_set takes exactly these valid fields: setting (one of " + names + ") and value (an integer)."
	}
	if known.choices > 0 && (value < 0 || value >= known.choices) {
		return request, name + " takes only these values: " + known.about + "."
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

// consent says how the user can allow a change. Only they can, on Android's own page.
func (r settingRequest) consent() string {
	name := disturb // For ring_volume as well, if the phone is silent.
	if known := settingNamed(r.Setting); known != nil && known.consent != "" {
		name = known.consent
	}
	return settingConsents[name] + ` Tell the user, and offer to open Android's page for it: device_run with action "consent.open" and args {"consent":"` + name + `"}. Only the user can allow it there.`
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
		if reply.Error == "needs_consent" && r.Value != nil {
			return fail(r.consent() + " Nothing was changed.")
		}
		message, known := settingErrors[reply.Error]
		if !known {
			return r.unconfirmed()
		}
		return fail(message + " Nothing was changed.")
	}
	if reply.Setting != r.Setting || reply.Value == nil || reply.Min == nil || reply.Max == nil ||
		*reply.Min > *reply.Max || !word.MatchString(reply.Mode) {
		return r.unconfirmed()
	}
	// The range is what can be set. Android can hold another value, and the mode says why.
	outside := *reply.Value < *reply.Min || *reply.Value > *reply.Max
	if outside && reply.Mode != "custom" && (reply.Mode != "muted" || *reply.Value != 0) {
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
		if result.Value != nearest && !strings.HasPrefix(result.Mode, "turning_") {
			notes = append(notes, "Android reports "+strconv.Itoa(result.Value)+" instead of "+strconv.Itoa(nearest)+", so the change did not fully apply.")
		}
	}
	switch result.Mode {
	case "adaptive":
		notes = append(notes, "Adaptive brightness is on, so Android can change the value again by itself.")
	case "custom":
		notes = append(notes, "The present value is outside the range that can be set here.")
	case "silent":
		notes = append(notes, "Do Not Disturb also shows as silent. "+endsDisturb)
	case "muted":
		notes = append(notes, "It is muted.")
	case "turning_on", "turning_off":
		notes = append(notes, "Android is still "+strings.Replace(result.Mode, "_", " it ", 1)+". Call system_get again before you say that it is done.")
	case "automatic":
		notes = append(notes, "Auto-rotate is on, so Android does not use this value now.")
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
		result := fail("The call ended before its turn. Nothing was changed.")
		if ctx.Err() == nil {
			result = s.system.perform(ctx, request)
		}
		s.mu.Lock()
		delete(s.system.active, mine)
		cancelled := mine.cancelled
		s.mu.Unlock()
		if !cancelled {
			s.send(id, result, nil)
		}
	})
}

// cancelSystem stops one call, or all of them without an id. A waiting call is never sent.
// One that Android already has may still take effect.
func (s *server) cancelSystem(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for active := range s.system.active {
		if id == "" || active.id == id {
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
