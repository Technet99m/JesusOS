import QtQuick
import Quickshell.Io

// One hardware tool's answer. timeout also turns a missing tool into a normal
// failed exit, which reaches apply as empty text. This is a file of its own
// because a live reload that adds an inline component can blank the shell.
Process {
    required property var tool
    required property var apply
    // A write since this read started makes its answer stale.
    property bool stale: false
    property bool again: false
    command: ["timeout", "5"].concat(tool)
    function poll() {
        if (running)
            again = true
        else
            running = true
    }
    stdout: StdioCollector {
        id: out
    }
    onExited: code => {
        if (!again && !stale)
            apply(code === 0 ? out.text : "")
    }
    onRunningChanged: if (!running && again) {
        again = false
        Qt.callLater(poll)
    }
}
