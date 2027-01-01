import QtQuick
import Quickshell
import "ClockTime.js" as Time

FloatingWindow {
    id: app
    required property string mono
    required property ClockState clockState
    readonly property bool wide: width >= 560 && width > height
    property string page: "Clock"
    title: "Clock"
    color: MobileTheme.background
    implicitWidth: 440
    implicitHeight: 860
    onClosed: destroy()

    // Repaint only what this window shows. ClockState keeps the time itself.
    property int pulse: 0
    Timer {
        repeat: true
        interval: app.page === "Stopwatch" ? 40 : 200
        running: app.visible && (app.page === "Stopwatch" ? app.clockState.stopwatchRunning : app.page === "Timer" && app.clockState.timers.some(t => t.endsAt))
        onTriggered: app.pulse++
    }
    SystemClock {
        id: clock
        enabled: app.visible
        precision: app.page === "Clock" ? SystemClock.Seconds : SystemClock.Minutes
    }

    component Label: Text {
        font.family: app.mono
        font.pixelSize: 16
        color: MobileTheme.ink
        textFormat: Text.PlainText
    }
    component Card: Rectangle {
        radius: 18
        border.color: MobileTheme.alpha(MobileTheme.accent, 0x38 / 255)
        gradient: Gradient {
            GradientStop {
                position: 0
                color: MobileTheme.alpha(MobileTheme.tone("#385054"), 0xa3 / 255)
            }
            GradientStop {
                position: 1
                color: MobileTheme.alpha(MobileTheme.tone("#223235"), 0xc4 / 255)
            }
        }
    }

    Rectangle {
        anchors.fill: parent
        gradient: Gradient {
            GradientStop {
                position: 0
                color: MobileTheme.tone("#20383c")
            }
            GradientStop {
                position: 0.45
                color: MobileTheme.background
            }
            GradientStop {
                position: 1
                color: MobileTheme.tone("#142124")
            }
        }
    }
    Row {
        id: tabs
        width: parent.width
        // Leave the label and Save reachable while the keyboard is up.
        visible: !alarms.compact
        height: !visible ? 0 : app.wide ? 48 : 64
        Repeater {
            model: ["Alarm", "Clock", "Timer", "Stopwatch"]
            Item {
                id: tab
                required property string modelData
                readonly property bool current: app.page === modelData
                width: tabs.width / 4
                height: tabs.height
                Accessible.role: Accessible.PageTab
                Accessible.name: modelData
                Accessible.onPressAction: app.page = modelData
                Label {
                    anchors.centerIn: parent
                    text: tab.modelData
                    font.pixelSize: tabs.width < 350 ? 12 : tabs.width < 400 ? 13 : 15
                    font.weight: tab.current ? Font.DemiBold : Font.Normal
                    color: tab.current ? MobileTheme.accent : MobileTheme.muted
                }
                Rectangle {
                    anchors.bottom: parent.bottom
                    width: parent.width
                    height: tab.current ? 3 : 1
                    color: tab.current ? MobileTheme.accent : MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
                }
                TapHandler {
                    onTapped: app.page = tab.modelData
                }
            }
        }
    }
    Item {
        id: body
        anchors {
            fill: parent
            topMargin: tabs.height
        }

        Item {
            anchors.fill: parent
            visible: app.page === "Clock"
            Item {
                id: dial
                width: app.wide ? Math.min(parent.height - 20, parent.width * 0.44, 360) : Math.min(parent.width - 48, parent.height * 0.6, 400)
                height: width
                x: (parent.width * (app.wide ? 0.5 : 1) - width) / 2
                y: app.wide ? (parent.height - height) / 2 : Math.max(16, parent.height * 0.08)
                readonly property int second: clock.seconds
                Repeater {
                    model: 60
                    Rectangle {
                        required property int index
                        readonly property bool now: index === dial.second
                        x: dial.width / 2 - width / 2
                        width: now ? 5 : index % 5 ? 2 : 3
                        height: now ? 22 : index % 5 ? 9 : 15
                        radius: width / 2
                        color: now ? "#febc01" : index < dial.second ? MobileTheme.accent : MobileTheme.tone("#4a6669")
                        transform: Rotation {
                            origin.x: width / 2
                            origin.y: dial.height / 2
                            angle: index * 6
                        }
                    }
                }
                Column {
                    anchors.centerIn: parent
                    spacing: 8
                    Label {
                        anchors.horizontalCenter: parent.horizontalCenter
                        text: Time.clock(clock.hours, clock.minutes, app.clockState.hour24).split(" ")[0]
                        font.pixelSize: dial.width / 4.3
                        font.weight: Font.Light
                    }
                    Label {
                        anchors.horizontalCenter: parent.horizontalCenter
                        text: Qt.formatDateTime(clock.date, app.clockState.hour24 ? "ddd d MMM" : "ap · ddd d MMM")
                        color: MobileTheme.accent
                        font.pixelSize: Math.min(17, dial.width / 12)
                    }
                }
            }
            Card {
                id: upcoming
                x: app.wide ? parent.width / 2 : 20
                y: app.wide ? (parent.height - height) / 2 : dial.y + dial.height + 32
                width: parent.width - x - 20
                height: 76
                readonly property real at: {
                    void clock.minutes
                    void app.clockState.alarms
                    void app.clockState.snoozes
                    return app.clockState.nextRing()
                }
                Accessible.role: Accessible.Button
                Accessible.name: summary.text
                Accessible.onPressAction: app.page = "Alarm"
                Column {
                    x: 18
                    anchors.verticalCenter: parent.verticalCenter
                    spacing: 4
                    Label {
                        text: "Next alarm"
                        color: MobileTheme.muted
                        font.pixelSize: 13
                    }
                    Label {
                        id: summary
                        text: {
                            if (!isFinite(upcoming.at))
                                return "None set"
                            const at = new Date(upcoming.at)
                            return Qt.formatDateTime(at, "ddd ") + Time.clock(at.getHours(), at.getMinutes(), app.clockState.hour24)
                        }
                    }
                }
                TapHandler {
                    onTapped: app.page = "Alarm"
                }
            }
        }

        ClockAlarms {
            id: alarms
            compact: app.wide && app.height < 244 && visible && !!draft
            wide: app.wide
            anchors.fill: parent
            visible: app.page === "Alarm"
            mono: app.mono
            clockState: app.clockState
            minute: clock.minutes
        }

        ClockTimers {
            wide: app.wide
            anchors.fill: parent
            visible: app.page === "Timer"
            mono: app.mono
            clockState: app.clockState
            pulse: app.pulse
        }

        Item {
            id: stopwatch
            anchors.fill: parent
            visible: app.page === "Stopwatch"
            readonly property real elapsed: {
                void app.pulse
                void app.clockState.stopwatchRunning
                void app.clockState.stopwatchBase
                return app.clockState.stopwatch()
            }
            Row {
                id: total
                x: (parent.width * (app.wide ? 0.46 : 1) - width) / 2
                y: app.wide ? (actions.y - height) / 2 : Math.max(24, parent.height * 0.12)
                Label {
                    id: seconds
                    text: Time.duration(stopwatch.elapsed)
                    font.pixelSize: Math.min(84, (stopwatch.width * (app.wide ? 0.46 : 1) - 40) / (0.62 * (text.length + 1.6)))
                    font.weight: Font.Light
                }
                Label {
                    anchors.baseline: seconds.baseline
                    text: Time.hundredths(stopwatch.elapsed)
                    font.pixelSize: seconds.font.pixelSize / 2
                    color: MobileTheme.accent
                }
            }
            ListView {
                anchors {
                    top: app.wide ? parent.top : total.bottom
                    topMargin: app.wide ? 10 : 28
                    bottom: actions.top
                    bottomMargin: app.wide ? 10 : 16
                    right: parent.right
                    rightMargin: 20
                }
                width: parent.width * (app.wide ? 0.54 : 1) - (app.wide ? 20 : 40)
                clip: true
                boundsBehavior: Flickable.StopAtBounds
                model: app.clockState.laps
                delegate: Item {
                    id: lap
                    required property int index
                    required property var modelData
                    width: ListView.view.width
                    height: 44
                    readonly property real split: modelData - (app.clockState.laps[index + 1] ?? 0)
                    Label {
                        anchors.verticalCenter: parent.verticalCenter
                        text: "#" + (app.clockState.laps.length - lap.index)
                        color: MobileTheme.muted
                        font.pixelSize: 14
                    }
                    Label {
                        anchors.centerIn: parent
                        text: "+" + Time.duration(lap.split) + Time.hundredths(lap.split)
                        font.pixelSize: 14
                    }
                    Label {
                        anchors {
                            right: parent.right
                            verticalCenter: parent.verticalCenter
                        }
                        text: Time.duration(lap.modelData) + Time.hundredths(lap.modelData)
                        color: MobileTheme.accent
                        font.pixelSize: 14
                    }
                    Rectangle {
                        anchors.bottom: parent.bottom
                        width: parent.width
                        height: 1
                        color: MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
                    }
                }
            }
            Row {
                id: actions
                anchors {
                    bottom: parent.bottom
                    bottomMargin: app.wide ? 12 : 28
                    horizontalCenter: parent.horizontalCenter
                }
                spacing: 12
                readonly property real part: (stopwatch.width - 64) / 3
                ClockButton {
                    width: actions.part
                    height: 64
                    mono: app.mono
                    label: "Reset"
                    enabled: stopwatch.elapsed > 0
                    onTapped: app.clockState.resetStopwatch()
                }
                ClockButton {
                    width: actions.part
                    height: 64
                    mono: app.mono
                    label: app.clockState.stopwatchRunning ? "Pause" : "Start"
                    primary: true
                    onTapped: app.clockState.toggleStopwatch()
                }
                ClockButton {
                    width: actions.part
                    height: 64
                    mono: app.mono
                    label: "Lap"
                    enabled: app.clockState.stopwatchRunning
                    onTapped: app.clockState.lap()
                }
            }
        }
    }
}
