import QtQuick
import QtQuick.Controls
import QtQuick.Shapes

Column {
    id: launcher
    required property var entries
    required property string mono
    required property real availableHeight
    required property bool compact
    required property real dismissWidth
    readonly property real fieldHeight: compact ? Math.min(48, Math.max(0, Math.floor((availableHeight - spacing) / 2))) : 52
    signal launch(var app)
    signal cancel
    readonly property string query: search.text.trim().toLowerCase()
    readonly property var matches: entries.filter(app => !query || (app.name + " " + (app.keywords || "")).toLowerCase().includes(query))
    spacing: compact ? 4 : 14

    onVisibleChanged: {
        search.clear()
        search.focus = false
        list.positionViewAtBeginning()
    }
    TextField {
        id: search
        width: parent.width - (launcher.compact ? launcher.dismissWidth + 8 : 0)
        height: launcher.fieldHeight
        font.family: launcher.mono
        font.pixelSize: 16
        leftPadding: 38
        rightPadding: 48
        placeholderText: "Find an app"
        placeholderTextColor: "#a8c6c4"
        color: "#e2f4f1"
        selectionColor: "#87d5d3"
        selectedTextColor: "#162224"
        background: Rectangle {
            radius: 12
            color: "#162224"
            border.color: search.activeFocus ? "#87d5d3" : "#507476"
            border.width: search.activeFocus ? 2 : 1
        }
        Text {
            x: 14
            anchors.verticalCenter: parent.verticalCenter
            text: ">"
            font: search.font
            color: "#87d5d3"
        }
        Text {
            anchors.right: parent.right
            visible: search.text.length > 0
            width: 48
            height: parent.height
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
            text: "×"
            font.family: launcher.mono
            font.pixelSize: 22
            color: "#87d5d3"
            Accessible.name: "Clear search"
            Accessible.role: Accessible.Button
            Accessible.onPressAction: search.clear()
            TapHandler {
                onTapped: search.clear()
            }
        }
        onAccepted: if (launcher.matches.length)
            launcher.launch(launcher.matches[0])
        Keys.onEscapePressed: launcher.cancel()
    }
    ListView {
        id: list
        width: parent.width
        // Keep the field still while typing, even when only one match remains.
        orientation: launcher.compact ? ListView.Horizontal : ListView.Vertical
        height: Math.max(0, Math.min(launcher.availableHeight - search.height - launcher.spacing, launcher.compact ? 60 : launcher.entries.length * 68 - spacing))
        onOrientationChanged: positionViewAtBeginning()
        spacing: 8
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        model: launcher.matches
        onModelChanged: positionViewAtBeginning()
        Text {
            anchors.centerIn: parent
            visible: !list.count
            font.family: launcher.mono
            font.pixelSize: 16
            color: "#a8c6c4"
            text: "No matching apps"
        }
        delegate: Rectangle {
            id: row
            required property var modelData
            width: launcher.compact ? Math.min(288, ListView.view.width * 0.45) : ListView.view.width
            height: launcher.compact ? ListView.view.height : 60
            radius: 12
            color: tap.pressed ? "#3c6666" : "#304447"
            border.color: "#2487d5d3"
            Accessible.name: modelData.name
            Accessible.role: Accessible.Button
            Accessible.onPressAction: launcher.launch(modelData)
            Shape {
                x: 16
                anchors.verticalCenter: parent.verticalCenter
                width: 24
                height: 24
                ShapePath {
                    strokeColor: "#87d5d3"
                    fillColor: "transparent"
                    strokeWidth: 1.8
                    capStyle: ShapePath.RoundCap
                    joinStyle: ShapePath.RoundJoin
                    PathSvg {
                        path: row.modelData.glyph || "M4 4H20V20H4Z M4 9H20"
                    }
                }
            }
            Text {
                anchors {
                    left: parent.left
                    leftMargin: 56
                    right: parent.right
                    rightMargin: row.modelData.detail ? 122 : 46
                    verticalCenter: parent.verticalCenter
                }
                text: row.modelData.name
                textFormat: Text.PlainText
                elide: Text.ElideRight
                font.family: launcher.mono
                font.pixelSize: 17
                color: "#e2f4f1"
            }
            Text {
                anchors {
                    right: parent.right
                    rightMargin: 46
                    verticalCenter: parent.verticalCenter
                }
                text: row.modelData.detail ?? ""
                color: "#a8c6c4"
                font.family: launcher.mono
                font.pixelSize: 14
            }
            Text {
                anchors {
                    right: parent.right
                    rightMargin: 16
                    verticalCenter: parent.verticalCenter
                }
                text: "↗"
                color: "#87d5d3"
                font.family: launcher.mono
                font.pixelSize: 20
            }
            TapHandler {
                id: tap
                onTapped: launcher.launch(row.modelData)
            }
        }
    }
}
