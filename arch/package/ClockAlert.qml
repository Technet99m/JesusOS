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
    readonly property bool wide: width >= 460 && width > height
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
    color: MobileTheme.tone("#101d20")
    WlrLayershell.namespace: "jesus-clock"
    WlrLayershell.layer: WlrLayer.Overlay
    WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive

    component Label: Text {
        width: parent.width
        font.family: alert.mono
        font.pixelSize: 18
        color: MobileTheme.ink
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
        y: alert.wide ? (parent.height - height) / 2 : parent.height * 0.2
        width: alert.wide ? parent.width * 0.55 - 36 : parent.width - 48
        spacing: alert.wide ? 8 : 18
        Label {
            text: alert.title
            color: MobileTheme.accent
            font.pixelSize: 22
        }
        Label {
            text: Qt.formatDateTime(now.date, alert.hour24 ? "HH:mm" : "h:mm ap")
            font.pixelSize: Math.min(alert.wide ? 68 : 92, width / (alert.hour24 ? 3.4 : 5.2))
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
        x: alert.wide ? parent.width * 0.55 + 12 : 24
        y: alert.wide ? (parent.height - height) / 2 : parent.height - height - 48
        width: parent.width - x - 24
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
