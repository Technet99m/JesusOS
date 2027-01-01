import QtQuick
import QtQuick.Shapes

Rectangle {
    id: button
    required property string mono
    property string label: ""
    property string name: label
    property string glyph: ""
    property bool primary: false
    property bool active: false
    readonly property color ink: primary ? MobileTheme.accentInk : active ? MobileTheme.accent : MobileTheme.ink
    signal tapped
    implicitWidth: Math.max(48, content.width + 28)
    implicitHeight: 48
    radius: Math.min(24, height / 2)
    opacity: enabled ? 1 : 0.35
    color: primary ? (tap.pressed ? MobileTheme.highlight : MobileTheme.accent) : tap.pressed ? MobileTheme.pressed : active ? MobileTheme.tone("#2f5254") : MobileTheme.tone("#263a3d")
    border.color: primary ? MobileTheme.highlight : active ? MobileTheme.alpha(MobileTheme.accent, 0x66 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
    Accessible.role: Accessible.Button
    Accessible.name: name
    Accessible.onPressAction: if (enabled)
        tapped()
    Row {
        id: content
        anchors.centerIn: parent
        spacing: 8
        Shape {
            visible: button.glyph !== ""
            anchors.verticalCenter: parent.verticalCenter
            width: 24
            height: 24
            ShapePath {
                strokeColor: button.ink
                fillColor: "transparent"
                strokeWidth: 1.8
                capStyle: ShapePath.RoundCap
                joinStyle: ShapePath.RoundJoin
                PathSvg {
                    path: button.glyph
                }
            }
        }
        Text {
            visible: button.label !== ""
            anchors.verticalCenter: parent.verticalCenter
            text: button.label
            textFormat: Text.PlainText
            font.family: button.mono
            font.pixelSize: 16
            font.weight: button.primary ? Font.DemiBold : Font.Normal
            color: button.ink
        }
    }
    TapHandler {
        id: tap
        gesturePolicy: TapHandler.ReleaseWithinBounds
        onTapped: button.tapped()
    }
}
