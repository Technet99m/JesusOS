import QtQuick
import Quickshell.Io

// One hardware tool's answer. timeout also turns a missing tool into a normal
// failed exit, which reaches apply as empty text. This is a file of its own
// because a live reload that adds an inline component can blank the shell.
Process {
    required property var tool
    required property var apply
    // Routine refreshes share the in-flight read. Only a write to this
    // control invalidates its answer, even if the write finishes first.
    property bool writing: false
    property string pendingSwitch: ""
    property bool stale: false
    command: ["timeout", "5"].concat(tool)
    onWritingChanged: {
        if (writing)
            stale = running
        else
            poll()
    }
    function poll() {
        if (running || writing)
            return
        stale = false
        running = true
    }
    stdout: StdioCollector {
        id: out
    }
    onExited: code => {
        if (stale) {
            Qt.callLater(poll)
            return
        }
        apply(code === 0 ? out.text : "")
        pendingSwitch = ""
    }
}
