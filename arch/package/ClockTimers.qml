import QtQuick
import "ClockTime.js" as Time

Item {
    id: page
    required property string mono
    required property ClockState clockState
    required property int pulse
    required property bool wide
    property bool adding: false
    property string digits: ""
    readonly property bool entry: adding || !clockState.timers.length

    component Label: Text {
        font.family: page.mono
        font.pixelSize: 16
        color: MobileTheme.ink
        textFormat: Text.PlainText
    }

    Item {
        id: keypad
        visible: page.entry
        anchors.fill: parent
        readonly property real keyHeight: page.wide ? Math.min(72, Math.floor((page.height - 20) / 4)) : Math.max(48, Math.min(72, (page.height - 270) / 4))
        Row {
            id: readout
            x: page.width * (page.wide ? 0.75 : 0.5) - width / 2
            y: page.wide ? page.height / 2 - height - 8 : Math.max(8, (page.height - height - keys.height - 132) / 2)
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
                        font.pixelSize: page.width < 360 || (page.wide && page.width < 540) ? 44 : 54
                        font.weight: Font.Light
                        color: page.digits.length > (2 - unit.index) * 2 ? MobileTheme.accent : MobileTheme.tone("#7f9b9a")
                    }
                    Label {
                        anchors.baseline: value.baseline
                        text: unit.modelData
                        color: MobileTheme.muted
                    }
                }
            }
        }
        Grid {
            id: keys
            columns: 3
            x: page.width * (page.wide ? 0.25 : 0.5) - width / 2
            y: page.wide ? (page.height - height) / 2 : readout.y + readout.height + 24
            spacing: page.wide ? 4 : 10
            readonly property real keyWidth: (Math.min(page.width * (page.wide ? 0.5 : 1) - 40, 360) - 2 * spacing) / 3
            Repeater {
                model: ["1", "2", "3", "4", "5", "6", "7", "8", "9", "00", "0", "⌫"]
                ClockButton {
                    required property string modelData
                    width: keys.keyWidth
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
        id: timers
        visible: !page.entry
        anchors {
            fill: parent
            leftMargin: 20
            rightMargin: page.wide ? 104 : 20
            topMargin: page.wide ? 8 : 20
            bottomMargin: page.wide ? 8 : 108
        }
        spacing: 14
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        // ClockState replaces the array on every pause, reset or extension.
        // Keep the delegates and scroll position while the count is unchanged.
        model: page.clockState.timers.length
        delegate: Rectangle {
            id: card
            required property int index
            readonly property var timer: page.clockState.timers[index]
            readonly property real rest: {
                void page.pulse
                return page.clockState.remaining(timer)
            }
            width: ListView.view.width
            height: 196
            radius: 18
            color: MobileTheme.tone("#263a3d")
            border.color: timer.endsAt ? MobileTheme.alpha(MobileTheme.accent, 0x88 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x38 / 255)
            Label {
                x: 18
                y: 18
                text: "Timer " + Time.duration(card.timer.duration)
                color: MobileTheme.muted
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
                onTapped: page.clockState.removeTimer(card.timer.id)
            }
            Label {
                x: 18
                y: 46
                text: Time.countdown(card.rest)
                font.pixelSize: 50
                font.weight: Font.Light
                color: card.timer.endsAt ? MobileTheme.accent : MobileTheme.ink
            }
            Rectangle {
                x: 18
                y: 114
                width: parent.width - 36
                height: 4
                radius: 2
                color: MobileTheme.tone("#162729")
                Rectangle {
                    width: parent.width * Math.min(1, card.rest / card.timer.duration)
                    height: 4
                    radius: 2
                    color: MobileTheme.accent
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
                    onTapped: page.clockState.resetTimer(card.timer.id)
                }
                ClockButton {
                    width: actions.part
                    mono: page.mono
                    label: card.timer.endsAt ? "Pause" : "Start"
                    primary: true
                    size: 14
                    onTapped: page.clockState.toggleTimer(card.timer.id)
                }
                ClockButton {
                    width: actions.part
                    mono: page.mono
                    label: "+1 min"
                    size: 14
                    onTapped: page.clockState.extendTimer(card.timer.id)
                }
            }
        }
    }

    Row {
        x: !page.wide ? (parent.width - width) / 2 : page.entry ? parent.width * 0.75 - width / 2 : parent.width - width - 20
        y: !page.wide ? parent.height - height - 28 : page.entry ? parent.height / 2 + 8 : (parent.height - height) / 2
        spacing: 12
        readonly property real buttonLimit: page.wide && cancel.visible ? page.width / 4 - 12 : 140
        ClockButton {
            id: cancel
            visible: page.adding && page.clockState.timers.length > 0
            width: Math.min(120, parent.buttonLimit)
            height: 64
            mono: page.mono
            label: "Cancel"
            onTapped: page.adding = false
        }
        ClockButton {
            width: page.entry ? Math.min(140, parent.buttonLimit) : 64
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
                    Qt.callLater(timers.positionViewAtEnd)
                } else {
                    page.adding = true
                }
            }
        }
    }
}
