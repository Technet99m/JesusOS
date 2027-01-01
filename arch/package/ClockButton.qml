import QtQuick

Rectangle {
    id: button
    required property string mono
    required property string label
    property string name: label
    property bool primary: false
    property alias size: caption.font.pixelSize
    signal tapped
    implicitWidth: 48
    implicitHeight: 48
    radius: Math.min(20, height / 2)
    opacity: enabled ? 1 : 0.35
    color: primary ? (tap.pressed ? MobileTheme.highlight : MobileTheme.accent) : (tap.pressed ? MobileTheme.pressed : MobileTheme.panel)
    border.color: primary ? MobileTheme.highlight : MobileTheme.alpha(MobileTheme.accent, 0x38 / 255)
    Accessible.role: Accessible.Button
    Accessible.name: name
    Accessible.onPressAction: tapped()
    Text {
        id: caption
        anchors.centerIn: parent
        text: button.label
        textFormat: Text.PlainText
        font.family: button.mono
        font.pixelSize: 16
        font.weight: button.primary ? Font.DemiBold : Font.Normal
        color: button.primary ? MobileTheme.accentInk : MobileTheme.ink
    }
    TapHandler {
        id: tap
        gesturePolicy: TapHandler.ReleaseWithinBounds
        onTapped: button.tapped()
    }
}
