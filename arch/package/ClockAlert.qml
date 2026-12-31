import QtQuick
import Quickshell
import Quickshell.Wayland

// A ringing alarm or timer, above every app and the lock cover.
PanelWindow {
    id: alert
    required property string mono
    required property bool hour24
    required property string title
    required property string text
    required property int more
    required property string againLabel
    signal stopped
    signal again
    screen: Quickshell.screens.find(s => s.name === "DSI-1") || Quickshell.screens[0]
    anchors {
        left: true
        right: true
        top: true
        bottom: true
    }
    exclusionMode: ExclusionMode.Ignore
    color: "#101d20"
    WlrLayershell.namespace: "jesus-clock"
    WlrLayershell.layer: WlrLayer.Overlay
    WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive

    component Label: Text {
        width: parent.width
        font.family: alert.mono
        font.pixelSize: 18
        color: "#e2f4f1"
        textFormat: Text.PlainText
        horizontalAlignment: Text.AlignHCenter
        wrapMode: Text.Wrap
    }
    SystemClock {
        id: now
        precision: SystemClock.Minutes
    }
    Horizon {
        anchors.fill: parent
    }
    Column {
        x: 24
        y: parent.height * 0.2
        width: parent.width - 48
        spacing: 18
        Label {
            text: alert.title
            color: "#87d5d3"
            font.pixelSize: 22
        }
        Label {
            text: Qt.formatDateTime(now.date, alert.hour24 ? "HH:mm" : "h:mm ap")
            font.pixelSize: Math.min(92, width / (alert.hour24 ? 3.4 : 5.2))
            font.weight: Font.Light
        }
        Label {
            text: alert.text
            maximumLineCount: 3
            elide: Text.ElideRight
        }
        Label {
            visible: alert.more > 0
            text: "+" + alert.more + " more"
            color: "#ffda94"
        }
    }
    Column {
        anchors {
            left: parent.left
            right: parent.right
            bottom: parent.bottom
            margins: 24
            bottomMargin: 48
        }
        spacing: 14
        ClockButton {
            width: parent.width
            height: 76
            mono: alert.mono
            label: "Stop"
            primary: true
            onTapped: alert.stopped()
        }
        ClockButton {
            width: parent.width
            height: 64
            mono: alert.mono
            label: alert.againLabel
            onTapped: alert.again()
        }
    }
}
