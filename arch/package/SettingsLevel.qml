import QtQuick
import QtQuick.Controls

// Brightness or volume of DeviceControls. Volume carries its mute button.
Rectangle {
    id: level
    required property DeviceControls device
    required property string mono
    required property string key
    readonly property string title: device.names[key]
    readonly property int percent: device[key]
    readonly property bool muted: key === "volume" && device.muted
    height: 88
    color: "#304447"
    border.color: "#2487d5d3"
    radius: 16
    function set(value) {
        device.change(key, value)
        if (muted && value > 0)
            device.change("muted", false)
    }
    Text {
        x: 18
        y: 13
        text: level.title
        font.family: level.mono
        font.pixelSize: 16
        color: "#e2f4f1"
    }
    Text {
        anchors {
            right: parent.right
            rightMargin: 18
        }
        y: 13
        text: level.percent < 0 ? "Unavailable" : level.muted ? "Muted" : level.percent + "%"
        font.family: level.mono
        font.pixelSize: 16
        color: level.percent < 0 ? "#a8c6c4" : "#87d5d3"
    }
    Slider {
        id: slider
        Accessible.name: level.title
        x: 12
        y: 36
        width: level.width - 24 - (mute.visible ? mute.width + 6 : 0)
        height: 48
        from: level.key === "brightness" ? 1 : 0
        to: 100
        enabled: level.percent >= 0
        opacity: enabled ? 1 : 0.3
        stepSize: 1
        onMoved: {
            const rounded = Math.round(value)
            if (rounded !== level.percent)
                level.set(rounded)
        }
        // A read that lands during a drag must not pull the handle away.
        Binding {
            target: slider
            property: "value"
            value: level.percent
            when: !slider.pressed
            restoreMode: Binding.RestoreNone
        }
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
                color: level.muted ? "#497576" : "#87d5d3"
            }
        }
        handle: Rectangle {
            x: slider.leftPadding + slider.visualPosition * (slider.availableWidth - width)
            y: (slider.height - height) / 2
            width: 28
            height: 28
            radius: 14
            color: slider.pressed || slider.visualFocus ? "#febc01" : "#e2f4f1"
        }
    }
    Item {
        id: mute
        visible: level.key === "volume"
        enabled: level.percent >= 0
        opacity: enabled ? 1 : 0.4
        anchors {
            right: parent.right
            rightMargin: 12
        }
        y: 36
        width: 76
        height: 48
        activeFocusOnTab: visible
        function trigger() {
            level.device.change("muted", !level.device.muted)
        }
        Keys.onSpacePressed: trigger()
        Keys.onReturnPressed: trigger()
        Accessible.role: Accessible.CheckBox
        Accessible.name: "Mute"
        Accessible.checkable: true
        Accessible.checked: level.muted
        Accessible.onPressAction: trigger()
        Accessible.onToggleAction: trigger()
        Rectangle {
            y: 5
            width: parent.width
            height: 38
            radius: 12
            color: level.muted ? "#87d5d3" : "#1f3033"
            border.width: mute.activeFocus ? 2 : 1
            border.color: mute.activeFocus ? "#febc01" : "#2487d5d3"
            Text {
                anchors.centerIn: parent
                text: level.muted ? "Unmute" : "Mute"
                font.family: level.mono
                font.pixelSize: 14
                color: level.muted ? "#162729" : "#e2f4f1"
            }
        }
        TapHandler {
            onTapped: mute.trigger()
        }
    }
}
