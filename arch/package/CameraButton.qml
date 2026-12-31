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
    readonly property color ink: primary ? "#162729" : active ? "#87d5d3" : "#e2f4f1"
    signal tapped
    implicitWidth: Math.max(48, content.width + 28)
    implicitHeight: 48
    radius: Math.min(24, height / 2)
    opacity: enabled ? 1 : 0.35
    color: primary ? (tap.pressed ? "#bce6d8" : "#87d5d3") : tap.pressed ? "#3c6666" : active ? "#2f5254" : "#263a3d"
    border.color: primary ? "#bce6d8" : active ? "#6687d5d3" : "#2487d5d3"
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
