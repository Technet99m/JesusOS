import QtQuick
import Quickshell
import Quickshell.Io

Scope {
    id: state
    readonly property bool simulated: Quickshell.env("JESUSOS_SIMULATOR") === "1"
    property int brightness: simulated ? 100 : -1
    property int volume: simulated ? 55 : -1
    property bool muted: false
    property bool hour24: true
    property string error: ""

    // Read the actual device on open and after writes. Missing services leave
    // their controls disabled. The viewer never starts either hardware tool.
    function refresh() {
        if (simulated)
            return
        light.running = true
        sound.running = true
    }
    Process {
        id: light
        command: ["brightnessctl", "-c", "backlight", "-m", "info"]
        stdout: SplitParser {
            onRead: line => {
                const n = parseInt(line.split(",")[3])
                if (isFinite(n))
                    state.brightness = n
            }
        }
        onExited: code => {
            if (code !== 0)
                state.brightness = -1
        }
    }
    Process {
        id: sound
        command: ["wpctl", "get-volume", "@DEFAULT_AUDIO_SINK@"]
        stdout: SplitParser {
            onRead: line => {
                const level = line.match(/Volume:\s+([\d.]+)/)
                if (level) {
                    state.volume = Math.round(Number(level[1]) * 100)
                    state.muted = line.includes("[MUTED]")
                }
            }
        }
        onExited: code => {
            if (code !== 0)
                state.volume = -1
        }
    }
    function change(key, value) {
        if (simulated) {
            state[key] = value
            return
        }
        if (write.running)
            return
        error = ""
        if (key === "brightness")
            write.command = ["brightnessctl", "-c", "backlight", "set", Math.max(1, value) + "%"]
        else if (key === "volume")
            write.command = ["wpctl", "set-volume", "@DEFAULT_AUDIO_SINK@", value + "%"]
        else if (key === "muted")
            write.command = ["wpctl", "set-mute", "@DEFAULT_AUDIO_SINK@", value ? "1" : "0"]
        else
            return
        write.running = true
    }
    Process {
        id: write
        onExited: code => {
            if (code !== 0)
                state.error = "Could not apply change"
            state.refresh()
        }
    }
}
