import QtQuick
import Quickshell
import Quickshell.Io

// Controls squeekboard, which types through Wayland's input-method protocol
// and opens by itself for focused text fields.
Scope {
    id: keyboard
    readonly property bool available: watch.available
    readonly property bool open: watch.visible
    // Set while a cover or drawer owns the screen. The keyboard closes.
    property bool blocked: false
    onBlockedChanged: if (blocked && open)
        hide()
    onOpenChanged: if (open && blocked)
        hide()

    function show() {
        if (!blocked)
            request(true)
    }
    function hide() {
        request(false)
    }
    // For apps that never announce their text fields.
    function toggle() {
        if (open)
            hide()
        else
            show()
    }
    function request(visible) {
        Quickshell.execDetached(["gdbus", "call", "--session", "--dest", "sm.puri.OSK0", "--object-path", "/sm/puri/OSK0", "--method", "sm.puri.OSK0.SetVisible", String(visible)])
    }

    IpcHandler {
        target: "keyboard"
        // The ipc command keeps the name "show" for itself.
        function open(): void {
            keyboard.show()
        }
        function hide(): void {
            keyboard.hide()
        }
        function toggle(): void {
            keyboard.toggle()
        }
        function state(): string {
            return !keyboard.available ? "unavailable" : keyboard.open ? "open" : "closed"
        }
    }

    // Reports only the name owner and the Visible property, never typed text.
    Process {
        id: watch
        property bool available: false
        property bool visible: false
        running: true
        command: ["gdbus", "monitor", "--session", "--dest", "sm.puri.OSK0", "--object-path", "/sm/puri/OSK0"]
        stdout: SplitParser {
            onRead: line => {
                if (line.includes(" is owned by ")) {
                    watch.available = true
                    initial.running = true
                } else if (line.includes(" does not have an owner")) {
                    watch.available = watch.visible = false
                } else {
                    const change = line.match(/'Visible': <(true|false)>/)
                    if (change)
                        watch.visible = change[1] === "true"
                }
            }
        }
        onExited: {
            available = visible = false
            retry.start()
        }
    }
    Process {
        id: initial
        command: ["gdbus", "call", "--session", "--dest", "sm.puri.OSK0", "--object-path", "/sm/puri/OSK0", "--method", "org.freedesktop.DBus.Properties.Get", "sm.puri.OSK0", "Visible"]
        stdout: SplitParser {
            onRead: line => watch.visible = line.includes("true")
        }
    }
    Timer {
        id: retry
        interval: 3000
        onTriggered: watch.running = true
    }
}
