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
    color: primary ? (tap.pressed ? "#bce6d8" : "#87d5d3") : (tap.pressed ? "#3c6666" : "#304447")
    border.color: primary ? "#bce6d8" : "#3887d5d3"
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
        color: button.primary ? "#162729" : "#e2f4f1"
    }
    TapHandler {
        id: tap
        gesturePolicy: TapHandler.ReleaseWithinBounds
        onTapped: button.tapped()
    }
}
