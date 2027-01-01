import QtQuick
import Quickshell
import Quickshell.Io

Scope {
    id: state
    readonly property bool simulated: Quickshell.env("JESUSOS_SIMULATOR") === "1"
    // Levels are 0-100 and switches 0 or 1. -1 means the phone has no such
    // hardware or service, which leaves its control disabled.
    property int brightness: simulated ? 100 : -1
    property int volume: simulated ? 55 : -1
    property bool muted: false
    property int wifi: simulated ? 1 : -1
    property int bluetooth: simulated ? 0 : -1
    property int torch: simulated ? 0 : -1
    property int microphone: simulated ? 1 : -1
    property int saver: simulated ? 0 : -1
    property int awake: simulated ? 0 : -1
    property int battery: simulated ? 82 : -1
    property bool charging: false
    property string network: ""
    property bool disconnected: false
    property bool hour24: true
    property string error: ""
    // Mute and volume share a read. A drag can still enqueue a mute while
    // the volume command is outstanding.
    readonly property var readers: ({
            brightness: light,
            volume: sound,
            muted: sound,
            microphone: mic,
            wifi: radio,
            bluetooth: blue,
            torch: lamp,
            saver: profile
        })
    function switching(key) {
        return readers[key]?.pendingSwitch === key
    }

    readonly property var names: ({
            brightness: "Brightness",
            volume: "Volume",
            muted: "Mute",
            wifi: "Wi-Fi",
            bluetooth: "Bluetooth",
            torch: "Torch",
            microphone: "Microphone",
            saver: "Battery saver",
            awake: "Keep awake",
            hour24: "24-hour clock"
        })

    function available(key) {
        return key === "muted" ? volume >= 0 : key === "hour24" || state[key] >= 0
    }

    // The clock choice is the shell's own, so it is saved everywhere. The other
    // values belong to the hardware. Only the simulator saves those, in its guest.
    FileView {
        id: store
        path: Quickshell.statePath("device.json")
        blockLoading: true
        printErrors: false
    }
    property bool restored: false
    onHour24Changed: save()
    function save() {
        if (!restored)
            return
        const saved = {
            hour24
        }
        if (simulated) {
            for (const key in names)
                saved[key] = state[key]
        }
        store.setText(JSON.stringify(saved))
    }
    function restore() {
        let saved
        try {
            saved = JSON.parse(store.text()) || {}
        } catch (e) {
            saved = {}
        }
        if (typeof saved.hour24 === "boolean")
            hour24 = saved.hour24
        if (simulated) {
            for (const key in names) {
                const value = saved[key]
                if (key === "muted" ? typeof value === "boolean" : key !== "hour24" && Number.isInteger(value) && value >= (key === "brightness" ? 1 : 0) && value <= (key === "brightness" || key === "volume" ? 100 : 1))
                    state[key] = value
            }
        }
        restored = true
    }
    Component.onCompleted: restore()

    // Read the phone when a panel opens, while it stays open and after writes.
    // The simulator returns before any of these tools can start.
    function refresh() {
        if (simulated)
            return
        for (const read of [light, sound, mic, radio, link, blue, lamp, profile, inhibit, power])
            read.poll()
    }

    function percent(text) {
        const n = parseInt(text.split(",")[3])
        return isFinite(n) ? n : -1
    }
    SettingsRead {
        id: light
        tool: ["brightnessctl", "-c", "backlight", "-m", "info"]
        apply: text => state.brightness = state.percent(text)
    }
    SettingsRead {
        id: lamp
        tool: ["brightnessctl", "-d", "white:torch", "-m", "info"]
        apply: text => state.torch = Math.min(1, state.percent(text))
    }
    SettingsRead {
        id: sound
        tool: ["wpctl", "get-volume", "@DEFAULT_AUDIO_SINK@"]
        apply: text => {
            const level = text.match(/Volume:\s+([\d.]+)/)
            state.volume = level ? Math.round(Number(level[1]) * 100) : -1
            state.muted = text.includes("[MUTED]")
        }
    }
    SettingsRead {
        id: mic
        tool: ["wpctl", "get-volume", "@DEFAULT_AUDIO_SOURCE@"]
        apply: text => state.microphone = !text.includes("Volume:") ? -1 : text.includes("[MUTED]") ? 0 : 1
    }
    SettingsRead {
        id: radio
        // nmcli translates state words even in terse mode. Keep names UTF-8.
        environment: ({
                LC_ALL: "C.UTF-8"
            })
        tool: ["nmcli", "-t", "-f", "WIFI-HW,WIFI", "radio"]
        apply: text => {
            const value = text.trim()
            state.wifi = value === "enabled:enabled" ? 1 : value === "enabled:disabled" ? 0 : -1
            if (state.wifi !== 1) {
                state.network = ""
                state.disconnected = false
            }
        }
    }
    SettingsRead {
        id: link
        // Also invalidate an in-flight connection read if the radio goes away.
        writing: radio.writing || state.wifi !== 1
        environment: radio.environment
        tool: ["nmcli", "-t", "-f", "TYPE,STATE,CONNECTION", "device"]
        apply: text => {
            const lines = text.split("\n")
            const prefix = "wifi:connected:"
            const line = lines.find(line => line.startsWith(prefix))
            state.network = line ? line.slice(prefix.length).replace(/\\(.)/g, "$1") : ""
            state.disconnected = !line && lines.some(line => line.startsWith("wifi:disconnected:"))
        }
    }
    SettingsRead {
        id: blue
        tool: ["rfkill", "-rn", "-o", "TYPE,SOFT,HARD"]
        apply: text => {
            const radios = text.split("\n").map(line => line.split(" ")).filter(r => r[0] === "bluetooth" && r[2] === "unblocked")
            state.bluetooth = !radios.length ? -1 : radios.some(r => r[1] === "unblocked") ? 1 : 0
        }
    }
    SettingsRead {
        id: profile
        tool: ["powerprofilesctl", "get"]
        apply: text => state.saver = !text.trim() ? -1 : text.trim() === "power-saver" ? 1 : 0
    }
    SettingsRead {
        id: inhibit
        tool: ["systemd-inhibit", "--list", "--no-legend", "--no-pager"]
        // Success prints nothing when no program holds a lock.
        apply: () => {}
        onExited: code => state.awake = code !== 0 ? -1 : hold.running ? 1 : 0
    }
    SettingsRead {
        id: power
        // Publish a complete pair from one supply, never a partial read from
        // an empty slot followed by the next battery's capacity or status.
        tool: ["sh", "-c", `for d in /sys/class/power_supply/*; do
            [ "$(cat "$d/type")" = Battery ] || continue
            [ "$(cat "$d/scope")" != Device ] || continue
            [ "$(cat "$d/present")" != 0 ] || continue
            level=$(cat "$d/capacity") || continue
            case $level in [0-9]|[1-9][0-9]|100) ;; *) continue ;; esac
            condition=$(cat "$d/status") || continue
            [ -n "$condition" ] || continue
            printf '%s\\n' "$level" "$condition"
            exit 0
        done 2>/dev/null
        exit 1`]
        apply: text => {
            const [level, status] = text.split("\n")
            const n = parseInt(level)
            state.battery = isFinite(n) ? n : -1
            state.charging = status === "Charging"
        }
    }

    // One write at a time. A newer value for a waiting key replaces it, so a
    // slider can follow the finger without a backlog.
    property var queue: []
    function change(key, value) {
        if (!available(key) || switching(key))
            return
        if (key === "hour24") {
            hour24 = value
            return
        }
        error = ""
        if (simulated) {
            state[key] = value
            save()
            return
        }
        if (key === "awake") {
            // Ignore a tap while the last lock is still closing.
            if (hold.running === (awake === 1)) {
                hold.running = !!value
                awake = value ? 1 : 0
            }
            return
        }
        // Follow the finger. The read after the write corrects a refused level.
        if (key === "brightness" || key === "volume")
            state[key] = value
        else
            readers[key].pendingSwitch = key
        readers[key].writing = true
        queue = queue.filter(item => item[0] !== key).concat([[key, value]])
        next()
    }
    function next() {
        if (write.running || !queue.length)
            return
        const [key, value] = queue[0]
        queue = queue.slice(1)
        write.key = key
        write.command = ["timeout", "10"].concat({
            brightness: ["brightnessctl", "-c", "backlight", "set", Math.max(1, value) + "%"],
            volume: ["wpctl", "set-volume", "@DEFAULT_AUDIO_SINK@", value + "%"],
            muted: ["wpctl", "set-mute", "@DEFAULT_AUDIO_SINK@", value ? "1" : "0"],
            microphone: ["wpctl", "set-mute", "@DEFAULT_AUDIO_SOURCE@", value ? "0" : "1"],
            wifi: ["nmcli", "radio", "wifi", value ? "on" : "off"],
            bluetooth: ["rfkill", value ? "unblock" : "block", "bluetooth"],
            torch: ["brightnessctl", "-d", "white:torch", "set", value ? "100%" : "0"],
            saver: ["powerprofilesctl", "set", value ? "power-saver" : "balanced"]
        }[key])
        write.running = true
    }
    Process {
        id: write
        property string key: ""
        onExited: code => {
            const read = state.readers[key]
            if (code !== 0 && !state.queue.some(item => item[0] === key)) {
                state.error = state.names[key] + " could not be changed"
                if (read.pendingSwitch === key)
                    read.pendingSwitch = ""
            }
            if (!state.queue.some(item => state.readers[item[0]] === read))
                read.writing = false
            Qt.callLater(state.next)
        }
    }

    // The lock lasts exactly as long as this process, so a crashed or closed
    // shell never leaves the phone awake.
    Process {
        id: hold
        command: ["systemd-inhibit", "--what=idle:sleep", "--mode=block", "--who=JesusOS", "--why=Keep awake", "cat"]
        stdinEnabled: true
        onExited: {
            if (state.awake === 1)
                state.error = state.names.awake + " could not be changed"
            state.awake = 0
        }
    }
}
