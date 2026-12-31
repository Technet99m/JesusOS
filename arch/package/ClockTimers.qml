import QtQuick
import "ClockTime.js" as Time

Item {
    id: page
    required property string mono
    required property ClockState clockState
    required property int pulse
    property bool adding: false
    property string digits: ""
    readonly property bool entry: adding || !clockState.timers.length

    component Label: Text {
        font.family: page.mono
        font.pixelSize: 16
        color: "#e2f4f1"
        textFormat: Text.PlainText
    }

    Column {
        id: keypad
        visible: page.entry
        anchors.horizontalCenter: parent.horizontalCenter
        y: Math.max(8, (page.height - height - 108) / 2)
        width: Math.min(page.width - 40, 360)
        spacing: 10
        readonly property real keyHeight: Math.max(48, Math.min(72, (page.height - 270) / 4))
        Row {
            anchors.horizontalCenter: parent.horizontalCenter
            bottomPadding: 14
            spacing: 14
            Repeater {
                model: ["h", "m", "s"]
                Row {
                    id: unit
                    required property int index
                    required property string modelData
                    Label {
                        id: value
                        text: page.digits.padStart(6, "0").slice(unit.index * 2, unit.index * 2 + 2)
                        font.pixelSize: keypad.width < 320 ? 44 : 54
                        font.weight: Font.Light
                        color: page.digits.length > (2 - unit.index) * 2 ? "#87d5d3" : "#7f9b9a"
                    }
                    Label {
                        anchors.baseline: value.baseline
                        text: unit.modelData
                        color: "#a8c6c4"
                    }
                }
            }
        }
        Grid {
            columns: 3
            spacing: 10
            Repeater {
                model: ["1", "2", "3", "4", "5", "6", "7", "8", "9", "00", "0", "⌫"]
                ClockButton {
                    required property string modelData
                    width: (keypad.width - 20) / 3
                    height: keypad.keyHeight
                    mono: page.mono
                    label: modelData
                    name: modelData === "⌫" ? "Delete digit" : modelData
                    size: 24
                    onTapped: {
                        if (modelData === "⌫")
                            page.digits = page.digits.slice(0, -1)
                        else if (page.digits.length + modelData.length <= 6)
                            page.digits = (page.digits + modelData).replace(/^0+/, "")
                    }
                }
            }
        }
    }

    ListView {
        visible: !page.entry
        anchors {
            fill: parent
            leftMargin: 20
            rightMargin: 20
            topMargin: 20
            bottomMargin: 108
        }
        spacing: 14
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        model: page.clockState.timers
        delegate: Rectangle {
            id: card
            required property var modelData
            readonly property real rest: {
                void page.pulse
                return page.clockState.remaining(modelData)
            }
            width: ListView.view.width
            height: 196
            radius: 18
            color: "#263a3d"
            border.color: modelData.endsAt ? "#8887d5d3" : "#3887d5d3"
            Label {
                x: 18
                y: 18
                text: "Timer " + Time.duration(card.modelData.duration)
                color: "#a8c6c4"
                font.pixelSize: 14
            }
            ClockButton {
                anchors {
                    right: parent.right
                    top: parent.top
                    margins: 6
                }
                mono: page.mono
                label: "×"
                name: "Delete timer"
                size: 22
                color: "transparent"
                border.width: 0
                onTapped: page.clockState.removeTimer(card.modelData.id)
            }
            Label {
                x: 18
                y: 46
                text: Time.countdown(card.rest)
                font.pixelSize: 50
                font.weight: Font.Light
                color: card.modelData.endsAt ? "#87d5d3" : "#e2f4f1"
            }
            Rectangle {
                x: 18
                y: 114
                width: parent.width - 36
                height: 4
                radius: 2
                color: "#162729"
                Rectangle {
                    width: parent.width * Math.min(1, card.rest / card.modelData.duration)
                    height: 4
                    radius: 2
                    color: "#87d5d3"
                }
            }
            Row {
                id: actions
                x: 14
                y: 132
                spacing: 8
                readonly property real part: (card.width - 44) / 3
                ClockButton {
                    width: actions.part
                    mono: page.mono
                    label: "Reset"
                    size: 14
                    onTapped: page.clockState.resetTimer(card.modelData.id)
                }
                ClockButton {
                    width: actions.part
                    mono: page.mono
                    label: card.modelData.endsAt ? "Pause" : "Start"
                    primary: true
                    size: 14
                    onTapped: page.clockState.toggleTimer(card.modelData.id)
                }
                ClockButton {
                    width: actions.part
                    mono: page.mono
                    label: "+1 min"
                    size: 14
                    onTapped: page.clockState.extendTimer(card.modelData.id)
                }
            }
        }
    }

    Row {
        anchors {
            bottom: parent.bottom
            bottomMargin: 28
            horizontalCenter: parent.horizontalCenter
        }
        spacing: 12
        ClockButton {
            visible: page.adding && page.clockState.timers.length > 0
            width: 120
            height: 64
            mono: page.mono
            label: "Cancel"
            onTapped: page.adding = false
        }
        ClockButton {
            width: page.entry ? 140 : 64
            height: 64
            radius: page.entry ? 20 : 32
            mono: page.mono
            label: page.entry ? "Start" : "+"
            name: page.entry ? "Start timer" : "Add timer"
            size: page.entry ? 16 : 28
            primary: true
            enabled: !page.entry || Time.keypad(page.digits) > 0
            onTapped: {
                if (page.entry) {
                    page.clockState.addTimer(Time.keypad(page.digits))
                    page.digits = ""
                    page.adding = false
                } else {
                    page.adding = true
                }
            }
        }
    }
}
