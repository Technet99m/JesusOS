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

    Timer {
        interval: 4000
        repeat: true
        triggeredOnStart: true
        running: settings.visible && !!page.Window.window?.active && !settings.device.simulated
        onTriggered: settings.device.refresh()
    }
    Flickable {
        id: page
        anchors.fill: parent
        contentHeight: sections.height + 64
        boundsBehavior: Flickable.StopAtBounds
        Column {
            id: sections
            x: 20
            y: 32
            width: parent.width - 40
            spacing: 10
            Text {
                text: "Settings"
                font.family: settings.mono
                font.pixelSize: 30
                font.weight: Font.DemiBold
                color: "#e2f4f1"
            }
            SettingsStatus {
                width: parent.width
                device: settings.device
                mono: settings.mono
            }
            Repeater {
                model: [
                    {
                        title: "Connections",
                        levels: [],
                        switches: ["wifi", "bluetooth"]
                    },
                    {
                        title: "Display and light",
                        levels: ["brightness"],
                        switches: ["torch", "hour24"]
                    },
                    {
                        title: "Sound",
                        levels: ["volume"],
                        switches: ["microphone"]
                    },
                    {
                        title: "Power",
                        levels: [],
                        switches: ["saver", "awake"]
                    }
                ]
                Column {
                    id: section
                    required property var modelData
                    width: sections.width
                    spacing: 10
                    Text {
                        topPadding: 12
                        text: section.modelData.title
                        font.family: settings.mono
                        font.pixelSize: 18
                        color: "#87d5d3"
                    }
                    Repeater {
                        model: section.modelData.levels
                        SettingsLevel {
                            required property string modelData
                            key: modelData
                            width: section.width
                            device: settings.device
                            mono: settings.mono
                        }
                    }
                    Repeater {
                        model: section.modelData.switches
                        SettingsToggle {
                            required property string modelData
                            key: modelData
                            row: true
                            width: section.width
                            device: settings.device
                            mono: settings.mono
                        }
                    }
                }
            }
            Text {
                topPadding: 12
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
    // An error from a control far down the page stays in view.
    Rectangle {
        visible: !!settings.device.error && page.contentY > 60
        anchors {
            left: parent.left
            right: parent.right
            bottom: parent.bottom
            margins: 20
        }
        height: refused.height + 28
        radius: 14
        color: "#304447"
        border.color: "#ffb4ab"
        SettingsStatus {
            id: refused
            x: 16
            y: 14
            width: parent.width - 32
            device: settings.device
            mono: settings.mono
        }
    }
}
