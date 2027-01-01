pragma Singleton
import QtQuick
import Quickshell
import Quickshell.Io
import "Tint.js" as Tint

Singleton {
    id: theme
    readonly property string defaultTint: Tint.glass
    readonly property string tint: preference.savedTint
    readonly property var tone: Tint.palette(tint)
    readonly property color accent: tone("#87d5d3")
    readonly property color accentInk: tone("#162729")
    readonly property color ink: tone("#e2f4f1")
    readonly property color muted: tone("#a8c6c4")
    readonly property color background: tone("#1a282b")
    readonly property color surface: tone("#232e30")
    readonly property color field: tone("#162224")
    readonly property color panel: tone("#304447")
    readonly property color pressed: tone("#3c6666")
    readonly property color highlight: tone("#bce6d8")
    readonly property color line: tone("#497576")

    function alpha(color: color, opacity: real): color {
        return Qt.rgba(color.r, color.g, color.b, opacity)
    }
    function setTint(value) {
        if (!Tint.valid(value))
            return false
        const next = value.toLowerCase()
        if (next === tint)
            return true
        preference.setText(next)
        if (next === tint)
            return true
        // FileView caches failed writes and would skip an identical retry.
        preference.reload()
        preference.waitForJob()
        return false
    }
    FileView {
        id: preference
        // Only broadcast a palette after the preference reaches disk.
        property string savedTint: Tint.glass
        path: Quickshell.statePath("mobile-tint")
        blockLoading: true
        blockWrites: true
        printErrors: false
        Component.onCompleted: savedTint = Tint.readTint(text())
        onSaved: savedTint = Tint.readTint(text())
    }

    // Generate transient overrides only inside the simulator. The packaged
    // phone's keyboard service and the host's GTK configuration stay separate.
    readonly property bool mobile: Quickshell.env("JESUSOS_MOBILE") === "1"
    readonly property bool guest: mobile && Quickshell.env("JESUSOS_SIMULATOR") === "1"
    FileView {
        id: keys
        path: theme.guest ? "/keyboard/style.css" : ""
        blockLoading: true
    }
    FileView {
        id: gtk
        path: theme.guest ? "/sim/gtk.css" : ""
        blockLoading: true
    }
    FileView {
        id: keyboard
        path: theme.guest ? "/run/phone/keys.css" : ""
        printErrors: false
    }
    FileView {
        id: editor
        path: theme.guest ? "/run/phone/editor.css" : ""
        printErrors: false
    }

    Component.onCompleted: update.restart()
    onToneChanged: update.restart()
    Timer {
        id: update
        interval: 60
        onTriggered: {
            if (!theme.mobile)
                return
            if (theme.guest) {
                keyboard.setText(keys.text().replace(/#[0-9a-f]{6}\b/gi, theme.tone))
                editor.setText(gtk.text().replace(/#[0-9a-f]{6}\b/gi, theme.tone))
                if (Quickshell.env("JESUSOS_ARDIA"))
                    Quickshell.execDetached(["/sim/ardia/browser", "tint", theme.pressed.toString()])
            }
            // Only derived six-digit RGB values enter the compositor config.
            const active = "rgb(" + theme.accent.toString().slice(1) + ")"
            const idle = "rgb(" + theme.surface.toString().slice(1) + ")"
            Quickshell.execDetached(["hyprctl", "eval", 'hl.config({general={col={active_border={colors={"' + active + '","' + idle + '"},angle=90},inactive_border="' + idle + '"}}})'])
        }
    }
}
