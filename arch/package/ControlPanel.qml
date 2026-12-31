import QtQuick
import QtQuick.Controls

Column {
    id: panel
    required property DeviceControls device
    required property string mono
    spacing: 12

    component Label: Text {
        font.family: panel.mono
        font.pixelSize: 16
        color: "#e2f4f1"
    }

    component Level: Rectangle {
        id: level
        required property string key
        required property string title
        readonly property int percent: panel.device[key]
        width: panel.width
        height: 100
        color: "#304447"
        radius: 16
        Label {
            x: 18
            y: 16
            text: level.title
        }
        Label {
            anchors {
                right: parent.right
                rightMargin: 18
            }
            y: 16
            color: "#87d5d3"
            text: level.percent < 0 ? "Unavailable" : Math.round(slider.value) + "%"
        }
        Slider {
            id: slider
            Accessible.name: level.title
            x: 12
            y: 42
            width: level.width - 24
            height: 52
            from: level.key === "brightness" ? 1 : 0
            to: 100
            enabled: level.percent >= 0
            opacity: enabled ? 1 : 0.3
            stepSize: 1
            value: level.percent
            onMoved: if (panel.device.simulated)
                panel.device.change(level.key, Math.round(value))
            onPressedChanged: if (!pressed && !panel.device.simulated)
                panel.device.change(level.key, Math.round(value))
            background: Rectangle {
                x: slider.leftPadding
                y: (slider.height - height) / 2
                width: slider.availableWidth
                height: 12
                radius: 6
                color: "#162729"
                Rectangle {
                    height: parent.height
                    radius: 6
                    width: slider.visualPosition * parent.width
                    color: "#87d5d3"
                }
            }
            handle: Rectangle {
                x: slider.leftPadding + slider.visualPosition * (slider.availableWidth - width)
                y: (slider.height - height) / 2
                width: 28
                height: 28
                radius: 14
                color: slider.pressed ? "#febc01" : "#e2f4f1"
            }
        }
    }

    component Toggle: Rectangle {
        id: toggle
        required property string label
        required property bool checked
        signal toggleRequested
        width: (panel.width - 12) / 2
        height: 62
        radius: 16
        color: checked ? "#87d5d3" : "#304447"
        opacity: enabled ? 1 : 0.5
        Accessible.role: Accessible.CheckBox
        Accessible.name: label
        Accessible.checked: checked
        Accessible.onPressAction: toggleRequested()
        Label {
            anchors.centerIn: parent
            text: toggle.label
            font.pixelSize: 15
            color: toggle.checked ? "#162729" : "#e2f4f1"
        }
        TapHandler {
            onTapped: toggle.toggleRequested()
        }
    }

    Level {
        key: "brightness"
        title: "Brightness"
    }
    Level {
        key: "volume"
        title: panel.device.muted ? "Volume · muted" : "Volume"
    }
    Row {
        spacing: 12
        Toggle {
            label: checked ? "Muted" : "Mute"
            checked: panel.device.muted
            enabled: panel.device.volume >= 0
            onToggleRequested: panel.device.change("muted", !checked)
        }
        Toggle {
            label: "24h clock"
            checked: panel.device.hour24
            onToggleRequested: panel.device.hour24 = !checked
        }
    }
    Label {
        text: panel.device.simulated ? "Simulated display and audio" : panel.device.error
        visible: !!text
        color: "#a8c6c4"
        font.pixelSize: 13
    }
}
