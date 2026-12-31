import QtQuick
import Quickshell

FloatingWindow {
    id: settings
    required property DeviceControls device
    required property string mono
    title: "JesusOS Settings"
    color: "#1a282b"
    implicitWidth: 440
    implicitHeight: 860
    onClosed: destroy()

    Flickable {
        anchors.fill: parent
        contentHeight: sections.height + 72
        boundsBehavior: Flickable.StopAtBounds
        Column {
            id: sections
            x: 20
            y: 32
            width: parent.width - 40
            spacing: 24
            Text {
                text: "Settings"
                font.family: settings.mono
                font.pixelSize: 30
                font.weight: Font.DemiBold
                color: "#e2f4f1"
            }
            ControlPanel {
                width: parent.width
                device: settings.device
                mono: settings.mono
            }
            Text {
                text: "Window gestures"
                font.family: settings.mono
                font.pixelSize: 18
                color: "#87d5d3"
            }
            Text {
                width: parent.width
                text: "Swipe with two fingers\n\n↑   Open another app\n← → Switch windows\n↓   Close this window"
                font.family: settings.mono
                font.pixelSize: 15
                lineHeight: 1.5
                wrapMode: Text.Wrap
                color: "#e2f4f1"
            }
        }
    }
}
