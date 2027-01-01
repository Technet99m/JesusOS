import QtQuick

// The status bar's keyboard toggle, sized like its neighbours.
Rectangle {
    id: button
    required property Keyboard keyboard
    width: 46
    height: 40
    radius: 10
    color: keyboard.open ? MobileTheme.alpha(MobileTheme.accent, 0x33 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x10 / 255)
    border.color: keyboard.open ? MobileTheme.alpha(MobileTheme.accent, 0x66 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
    opacity: keyboard.available ? 1 : 0.4
    Accessible.role: Accessible.Button
    Accessible.name: keyboard.open ? "Hide keyboard" : "Show keyboard"
    Accessible.onPressAction: trigger()
    function trigger() {
        keyboard.toggle()
    }
    Rectangle {
        anchors.centerIn: parent
        width: 24
        height: 17
        radius: 4
        color: "transparent"
        border.width: 2
        border.color: MobileTheme.accent
        Repeater {
            model: 6
            Rectangle {
                required property int index
                x: 5 + index % 3 * 6
                y: index < 3 ? 4 : 8
                width: 2
                height: 2
                color: MobileTheme.accent
            }
        }
        Rectangle {
            x: 7
            y: 12
            width: 10
            height: 2
            color: MobileTheme.accent
        }
    }
}
