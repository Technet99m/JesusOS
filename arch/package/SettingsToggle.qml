import QtQuick

// One switch of DeviceControls: a tile in quick settings, a row in Settings.
Rectangle {
    id: toggle
    required property DeviceControls device
    required property string mono
    required property string key
    property string title: device.names[key] ?? ""
    property bool row: false
    readonly property bool checked: device[key] === true || device[key] === 1
    readonly property string status: {
        if (!enabled)
            return "Unavailable"
        if (device.switching(key))
            return "Changing…"
        if (!checked)
            return "Off"
        if (key === "wifi") {
            // Names can be state words like "Off" or contain line separators.
            if (device.network)
                return "On · “" + device.network.replace(/[\r\n\u2028\u2029]/g, " ") + "”"
            if (device.disconnected)
                return "Disconnected"
        }
        return "On"
    }
    function trigger() {
        if (enabled)
            device.change(key, typeof device[key] === "boolean" ? !checked : checked ? 0 : 1)
    }
    enabled: device.available(key)
    height: row ? 68 : 62
    radius: 16
    color: checked && enabled && !row ? MobileTheme.accent : tap.pressed ? MobileTheme.pressed : MobileTheme.panel
    border.width: activeFocus ? 2 : 1
    border.color: activeFocus ? "#febc01" : MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
    readonly property color ink: checked && enabled && !row ? MobileTheme.accentInk : MobileTheme.ink
    activeFocusOnTab: true
    Keys.onSpacePressed: trigger()
    Keys.onReturnPressed: trigger()
    Accessible.role: Accessible.CheckBox
    Accessible.name: title
    Accessible.description: status
    Accessible.checkable: true
    Accessible.checked: checked
    Accessible.onPressAction: trigger()
    Accessible.onToggleAction: trigger()
    Column {
        x: toggle.row ? 18 : 14
        anchors.verticalCenter: parent.verticalCenter
        width: parent.width - 2 * x - (toggle.row ? 64 : 0)
        spacing: 3
        opacity: toggle.enabled ? 1 : 0.6
        Text {
            width: parent.width
            text: toggle.title
            textFormat: Text.PlainText
            elide: Text.ElideRight
            font.family: toggle.mono
            font.pixelSize: toggle.row ? 16 : 15
            fontSizeMode: Text.HorizontalFit
            minimumPixelSize: 12
            color: toggle.ink
        }
        Text {
            width: parent.width
            text: toggle.status
            textFormat: Text.PlainText
            elide: Text.ElideRight
            font.family: toggle.mono
            font.pixelSize: 13
            color: toggle.row || !toggle.checked || !toggle.enabled ? MobileTheme.muted : toggle.ink
        }
    }
    Rectangle {
        visible: toggle.row
        anchors {
            right: parent.right
            rightMargin: 18
            verticalCenter: parent.verticalCenter
        }
        width: 52
        height: 30
        radius: 15
        opacity: toggle.enabled ? 1 : 0.4
        color: toggle.checked ? MobileTheme.accent : MobileTheme.field
        Rectangle {
            x: toggle.checked ? 26 : 4
            y: 4
            width: 22
            height: 22
            radius: 11
            color: toggle.checked ? MobileTheme.accentInk : MobileTheme.muted
            Behavior on x {
                NumberAnimation {
                    duration: 120
                }
            }
        }
    }
    TapHandler {
        id: tap
        onTapped: toggle.trigger()
    }
}
