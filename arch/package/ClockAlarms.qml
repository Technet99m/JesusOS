import QtQuick
import QtQuick.Controls
import "ClockTime.js" as Time

Item {
    id: page
    required property string mono
    required property ClockState clockState
    required property int minute
    // The alarm in the editor, or null for the list.
    property var draft: null

    component Label: Text {
        font.family: page.mono
        font.pixelSize: 16
        color: "#e2f4f1"
        textFormat: Text.PlainText
    }
    component Wheel: Column {
        id: wheel
        required property string name
        required property int count
        required property int initial
        property var format: n => Time.two(n)
        readonly property alias value: tumbler.currentIndex
        width: 120
        spacing: 4
        function step(by) {
            tumbler.currentIndex = (tumbler.currentIndex + by + count) % count
        }
        ClockButton {
            width: parent.width
            mono: page.mono
            label: "▲"
            name: wheel.name + " up"
            onTapped: wheel.step(1)
        }
        Tumbler {
            id: tumbler
            width: parent.width
            height: 180
            model: wheel.count
            visibleItemCount: 3
            wrap: true
            Accessible.name: wheel.name
            Component.onCompleted: currentIndex = wheel.initial
            delegate: Label {
                required property int index
                text: wheel.format(index)
                font.pixelSize: page.clockState.hour24 || wheel.count === 60 ? 46 : 30
                font.weight: Font.Light
                opacity: Math.max(0.15, 1 - Math.abs(Tumbler.displacement) * 0.7)
                horizontalAlignment: Text.AlignHCenter
                verticalAlignment: Text.AlignVCenter
            }
        }
        ClockButton {
            width: parent.width
            mono: page.mono
            label: "▼"
            name: wheel.name + " down"
            onTapped: wheel.step(-1)
        }
    }

    Label {
        anchors.centerIn: parent
        visible: !page.draft && !page.clockState.alarms.length
        text: "No alarms"
        color: "#a8c6c4"
    }
    ListView {
        visible: !page.draft
        anchors {
            fill: parent
            leftMargin: 20
            rightMargin: 20
            topMargin: 20
            bottomMargin: 108
        }
        spacing: 12
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        model: page.clockState.alarms
        delegate: Rectangle {
            id: card
            required property var modelData
            readonly property real snoozed: {
                void page.clockState.snoozes
                return page.clockState.snoozeEnd(modelData.id)
            }
            readonly property string status: {
                void page.minute
                if (snoozed) {
                    const at = new Date(snoozed)
                    return "Snoozed to " + Time.clock(at.getHours(), at.getMinutes(), page.clockState.hour24)
                }
                return Time.dayNames(modelData.days) + (modelData.enabled ? " · " + Time.until(Time.nextAlarm(modelData, Date.now()) - Date.now()) : "")
            }
            width: ListView.view.width
            height: details.height + 32
            radius: 18
            color: "#263a3d"
            border.color: modelData.enabled || snoozed ? "#8887d5d3" : "#2487d5d3"
            Accessible.role: Accessible.Button
            Accessible.name: "Edit alarm " + time.text
            Accessible.onPressAction: page.draft = modelData
            TapHandler {
                onTapped: page.draft = card.modelData
            }
            Column {
                id: details
                x: 18
                y: 16
                width: parent.width - 112
                spacing: 4
                Label {
                    id: time
                    text: Time.clock(card.modelData.hour, card.modelData.minute, page.clockState.hour24)
                    font.pixelSize: page.clockState.hour24 ? 42 : 32
                    font.weight: Font.Light
                    color: card.modelData.enabled || card.snoozed ? "#e2f4f1" : "#7f9b9a"
                }
                Label {
                    visible: !!text
                    width: parent.width
                    text: card.modelData.label
                    elide: Text.ElideRight
                }
                Label {
                    width: parent.width
                    text: card.status
                    color: card.snoozed ? "#ffda94" : card.modelData.enabled ? "#87d5d3" : "#7f9b9a"
                    font.pixelSize: 13
                    wrapMode: Text.Wrap
                }
            }
            Item {
                id: toggle
                readonly property bool checked: card.modelData.enabled || !!card.snoozed
                anchors {
                    right: parent.right
                    rightMargin: 10
                    verticalCenter: parent.verticalCenter
                }
                width: 72
                height: 56
                Accessible.role: Accessible.CheckBox
                Accessible.name: "Alarm " + time.text
                Accessible.checked: checked
                Accessible.onPressAction: page.clockState.enableAlarm(card.modelData.id, !checked)
                Rectangle {
                    anchors.centerIn: parent
                    width: 54
                    height: 30
                    radius: 15
                    color: toggle.checked ? "#87d5d3" : "#162729"
                    border.color: "#5587d5d3"
                    Rectangle {
                        x: toggle.checked ? 27 : 3
                        y: 3
                        width: 24
                        height: 24
                        radius: 12
                        color: toggle.checked ? "#162729" : "#7f9b9a"
                    }
                }
                TapHandler {
                    gesturePolicy: TapHandler.ReleaseWithinBounds
                    onTapped: page.clockState.enableAlarm(card.modelData.id, !toggle.checked)
                }
            }
        }
    }
    Label {
        anchors {
            bottom: add.top
            bottomMargin: 8
            horizontalCenter: parent.horizontalCenter
        }
        visible: !page.draft && !!text
        text: page.clockState.error
        color: "#ffb4ab"
        font.pixelSize: 13
    }
    ClockButton {
        id: add
        visible: !page.draft
        anchors {
            bottom: parent.bottom
            bottomMargin: 28
            horizontalCenter: parent.horizontalCenter
        }
        width: 64
        height: 64
        radius: 32
        mono: page.mono
        label: "+"
        name: "Add alarm"
        size: 28
        primary: true
        onTapped: page.draft = {
            id: 0,
            hour: 7,
            minute: 0,
            days: [],
            label: ""
        }
    }

    Loader {
        anchors.fill: parent
        active: !!page.draft
        sourceComponent: Item {
            id: editor
            property var days: page.draft.days
            Flickable {
                id: scroll
                // The keyboard resizes the window after the field takes focus.
                // Keep the alarm label above the fixed Save and Cancel row.
                function revealLabel() {
                    if (label.activeFocus)
                        contentY = Math.max(0, form.y + label.y + label.height + 20 - height)
                }
                onHeightChanged: Qt.callLater(revealLabel)
                anchors {
                    fill: parent
                    bottomMargin: 108
                }
                contentHeight: form.height + 40
                clip: true
                boundsBehavior: Flickable.StopAtBounds
                Column {
                    id: form
                    x: 20
                    y: 20
                    width: parent.width - 40
                    spacing: 26
                    Row {
                        anchors.horizontalCenter: parent.horizontalCenter
                        spacing: 16
                        Wheel {
                            id: hour
                            name: "Hour"
                            count: 24
                            initial: page.draft.hour
                            format: n => page.clockState.hour24 ? Time.two(n) : (n % 12 || 12) + (n < 12 ? " am" : " pm")
                        }
                        Wheel {
                            id: minute
                            name: "Minute"
                            count: 60
                            initial: page.draft.minute
                        }
                    }
                    Row {
                        id: week
                        anchors.horizontalCenter: parent.horizontalCenter
                        spacing: 5
                        Repeater {
                            model: [1, 2, 3, 4, 5, 6, 0]
                            ClockButton {
                                required property int modelData
                                width: Math.min(48, (form.width - 30) / 7)
                                height: 48
                                mono: page.mono
                                label: "SMTWTFS"[modelData]
                                name: Time.dayNames([modelData])
                                primary: editor.days.includes(modelData)
                                onTapped: editor.days = primary ? editor.days.filter(d => d !== modelData) : editor.days.concat([modelData])
                            }
                        }
                    }
                    Label {
                        anchors.horizontalCenter: parent.horizontalCenter
                        text: Time.dayNames(editor.days)
                        color: "#87d5d3"
                        font.pixelSize: 14
                    }
                    TextField {
                        id: label
                        onActiveFocusChanged: scroll.revealLabel()
                        width: parent.width
                        height: 56
                        leftPadding: 18
                        text: page.draft.label
                        placeholderText: "Label"
                        placeholderTextColor: "#7f9b9a"
                        maximumLength: 60
                        font.family: page.mono
                        font.pixelSize: 16
                        color: "#e2f4f1"
                        background: Rectangle {
                            radius: 16
                            color: "#162729"
                            border.color: label.activeFocus ? "#87d5d3" : "#3887d5d3"
                        }
                    }
                    ClockButton {
                        visible: page.draft.id > 0
                        width: parent.width
                        height: 56
                        mono: page.mono
                        label: "Delete alarm"
                        border.color: "#88ffb4ab"
                        onTapped: {
                            const id = page.draft.id
                            page.draft = null
                            page.clockState.removeAlarm(id)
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
                    width: (editor.width - 52) / 2
                    height: 64
                    mono: page.mono
                    label: "Cancel"
                    onTapped: page.draft = null
                }
                ClockButton {
                    width: (editor.width - 52) / 2
                    height: 64
                    mono: page.mono
                    label: "Save"
                    primary: true
                    onTapped: {
                        const alarm = {
                            id: page.draft.id,
                            hour: hour.value,
                            minute: minute.value,
                            days: editor.days.slice().sort(),
                            label: label.text
                        }
                        page.draft = null
                        page.clockState.saveAlarm(alarm)
                    }
                }
            }
        }
    }
}
