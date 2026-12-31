import QtQuick
import Quickshell
import Quickshell.Io
import Quickshell.Wayland
import Quickshell.Services.Notifications

Scope {
    id: mobile
    property bool locked: true
    property bool promptOpen: false
    signal cornerRequested
    property string sheet: ""
    readonly property var phone: Quickshell.screens.find(s => s.name === "DSI-1") || Quickshell.screens[0]
    readonly property var apps: ToplevelManager.toplevels.values.filter(app => Quickshell.screens.length === 1 || app.screens.includes(phone))
    readonly property var current: ToplevelManager.activeToplevel
    readonly property color ink: "#e2f4f1"
    readonly property color teal: "#87d5d3"
    readonly property color amber: "#febc01"
    readonly property color surface: "#232e30"
    property string mono: "JetBrains Mono"
    SystemClock {
        id: clock
        precision: SystemClock.Minutes
    }

    function swipe(direction) {
        if (locked || promptOpen || sheet)
            return
        if (direction === "up")
            sheet = "launcher"
        else if (!current || !apps.includes(current))
            return
        else if (direction === "down")
            current.close()
        else if (direction === "left" || direction === "right") {
            const next = direction === "left" ? "right" : "left"
            Quickshell.execDetached(["hyprctl", "dispatch", 'hl.dsp.focus({ direction = "' + next + '" })'])
        }
    }
    IpcHandler {
        target: "mobile"
        function swipe(direction: string): void {
            mobile.swipe(direction)
        }
        function lock(): void {
            if (!mobile.promptOpen && !mobile.sheet)
                mobile.locked = true
        }
    }

    component Label: Text {
        font.family: mobile.mono
        font.pixelSize: 16
        color: mobile.ink
        textFormat: Text.PlainText
    }
    component Layer: PanelWindow {
        screen: mobile.phone
        anchors {
            left: true
            right: true
            top: true
            bottom: true
        }
        exclusionMode: ExclusionMode.Ignore
        color: "transparent"
    }

    Layer {
        id: backdrop
        WlrLayershell.namespace: "jesus-welcome"
        WlrLayershell.layer: WlrLayer.Background
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.None
        mask: Region {}
        Horizon {
            anchors.fill: parent
        }
        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            y: Math.round(parent.height * 0.31 - height / 2)
            width: Math.min(parent.width - 40, 400)
            height: terminal.implicitHeight + 44
            radius: 18
            gradient: Gradient {
                GradientStop {
                    position: 0
                    color: "#a331474a"
                }
                GradientStop {
                    position: 1
                    color: "#c419282b"
                }
            }
            border.color: "#3887d5d3"
            Column {
                id: terminal
                anchors.centerIn: parent
                spacing: 18
                Label {
                    text: "jesus@arch  ~  $  fetch"
                    color: mobile.teal
                    font.weight: Font.DemiBold
                    font.pixelSize: backdrop.width < 390 ? 14 : 16
                }
                Row {
                    spacing: backdrop.width < 390 ? 16 : 32
                    Label {
                        text: "   ##   \n   ##   \n########\n########\n   ##   \n   ##   \n   ##   \n   ##   \n   ##   "
                        color: mobile.amber
                        font.pixelSize: backdrop.width < 390 ? 14 : 17
                        font.weight: Font.Bold
                        lineHeight: 0.74
                    }
                    Column {
                        spacing: 7
                        Repeater {
                            model: ["os    JesusOS", "wm    Hyprland", "ui    Quickshell", "res   " + backdrop.width + "×" + backdrop.height]
                            Label {
                                required property string modelData
                                text: modelData
                                font.pixelSize: backdrop.width < 390 ? 13 : 16
                            }
                        }
                        Row {
                            spacing: 5
                            topPadding: 5
                            Repeater {
                                model: ["#497576", "#87d5d3", "#bce6d8", "#ffda94", "#febc01", "#ffb4ab"]
                                Rectangle {
                                    required property string modelData
                                    width: backdrop.width < 390 ? 16 : 21
                                    height: 10
                                    radius: 2
                                    color: modelData
                                }
                            }
                        }
                    }
                }
                Label {
                    text: "$ ▏"
                    color: mobile.teal
                }
            }
        }
    }

    // With no focused client Hyprland releases pointer grabs at layer edges.
    // Keep gestures on a single surface until the first app maps.
    PanelWindow {
        screen: mobile.phone
        anchors {
            left: true
            right: true
            top: true
        }
        implicitHeight: mobile.apps.length || mobile.promptOpen ? 54 : mobile.phone.height
        exclusiveZone: 54
        color: "transparent"
        WlrLayershell.namespace: "jesus-bar"
        WlrLayershell.layer: WlrLayer.Top
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.None
        MouseArea {
            anchors.fill: parent
            z: 1
            property point start
            onPressed: mouse => start = Qt.point(mouse.x, mouse.y)
            onReleased: mouse => {
                if (mobile.locked || mobile.promptOpen || mobile.sheet)
                    return
                if (start.y <= bar.height && Math.hypot(mouse.x - start.x, mouse.y - start.y) < 12) {
                    const row = start.x < width / 2 ? indicators : buttons
                    row.childAt(start.x - row.x, row.height / 2)?.trigger?.()
                } else if (start.y <= bar.height && mouse.y - start.y >= 54) {
                    mobile.sheet = start.x < bar.width / 2 ? "notifications" : "controls"
                    if (mobile.sheet === "controls")
                        device.refresh()
                } else if (start.y >= mobile.phone.height - 36 && (start.x <= 40 || start.x >= width - 40)) {
                    const inward = (mouse.x - start.x) * (start.x <= 40 ? 1 : -1)
                    const up = start.y - mouse.y
                    if (inward >= 32 && up >= 32 && inward < up * 3 && up < inward * 3)
                        mobile.cornerRequested()
                }
            }
        }
        Rectangle {
            id: bar
            readonly property int capacity: width < 355 ? 1 : width < 430 ? 2 : 3
            width: parent.width
            height: 54
            color: mobile.surface
            Row {
                id: indicators
                x: 48
                anchors.verticalCenter: parent.verticalCenter
                spacing: 2
                Repeater {
                    model: Math.min(bar.capacity, mobile.apps.length)
                    Rectangle {
                        required property int index
                        readonly property int number: index + Math.max(0, mobile.apps.indexOf(mobile.current) - bar.capacity + 1)
                        readonly property var app: mobile.apps[number]
                        readonly property bool focused: app === mobile.current
                        width: bar.width < 410 ? 32 : 40
                        height: 38
                        radius: 9
                        color: focused ? "#3387d5d3" : "#1087d5d3"
                        border.color: focused ? "#6687d5d3" : "#2487d5d3"
                        Behavior on color {
                            ColorAnimation {
                                duration: 150
                            }
                        }
                        Label {
                            anchors.centerIn: parent
                            text: number + 1
                            color: mobile.teal
                        }
                        function trigger() {
                            app?.activate()
                        }
                        Accessible.name: "Window " + (number + 1)
                        Accessible.role: Accessible.Button
                        Accessible.onPressAction: trigger()
                    }
                }
                Label {
                    visible: !mobile.apps.length
                    text: "~"
                    color: mobile.teal
                    font.pixelSize: 23
                }
            }
            Label {
                anchors.centerIn: parent
                text: Qt.formatDateTime(clock.date, device.hour24 ? "HH:mm" : "h:mm ap")
                font.pixelSize: bar.width < 355 ? 14 : 16
                font.weight: Font.DemiBold
            }
            Row {
                id: buttons
                anchors {
                    right: parent.right
                    rightMargin: 8
                    verticalCenter: parent.verticalCenter
                }
                spacing: 4
                Repeater {
                    model: ["lock", "new"]
                    Rectangle {
                        required property string modelData
                        width: 46
                        height: 40
                        radius: 10
                        color: "#1087d5d3"
                        border.color: "#2487d5d3"
                        Accessible.role: Accessible.Button
                        Accessible.name: modelData === "lock" ? "Lock screen" : "Open app"
                        Label {
                            anchors.centerIn: parent
                            visible: parent.modelData === "new"
                            text: "+"
                            font.pixelSize: 24
                            color: mobile.teal
                        }
                        Item {
                            anchors.centerIn: parent
                            visible: parent.modelData === "lock"
                            width: 16
                            height: 19
                            Rectangle {
                                x: 3
                                width: 10
                                height: 13
                                radius: 5
                                color: "transparent"
                                border.width: 2
                                border.color: mobile.teal
                            }
                            Rectangle {
                                y: 7
                                width: 16
                                height: 12
                                radius: 3
                                color: "#304043"
                                border.width: 2
                                border.color: mobile.teal
                            }
                        }
                        Accessible.onPressAction: trigger()
                        function trigger() {
                            if (modelData === "lock")
                                mobile.locked = true
                            else
                                mobile.swipe("up")
                        }
                    }
                }
            }
        }
    }

    DeviceControls {
        id: device
    }
    NotificationServer {
        id: notifications
        bodySupported: true
        onNotification: notification => notification.tracked = true
    }
    Component {
        id: settingsWindow
        Settings {
            device: mobile.deviceState
            mono: mobile.mono
        }
    }
    readonly property DeviceControls deviceState: device

    function settings() {
        sheet = ""
        device.refresh()
        settingsWindow.createObject(mobile, {
            visible: true
        })
    }
    readonly property var choices: {
        const entries = [
            {
                name: "Settings",
                open: () => mobile.settings()
            }
        ]
        if (device.simulated) {
            if (DesktopEntries.applications.values.some(app => app.id === "org.gnome.TextEditor")) {
                entries.push({
                    name: "Text Editor",
                    open: () => Quickshell.execDetached(["env", "GSK_RENDERER=cairo", "gnome-text-editor", "--standalone"])
                })
            }
            entries.push({
                name: "Terminal",
                open: () => Quickshell.execDetached(["foot", "-c", "/sim/foot.ini"])
            })
        } else {
            for (const app of DesktopEntries.applications.values.slice().sort((a, b) => a.name.localeCompare(b.name))) {
                if (!app.noDisplay)
                    entries.push({
                        name: app.name,
                        open: () => app.execute()
                    })
            }
        }
        return entries
    }

    component LaunchRow: Rectangle {
        id: action
        required property string label
        signal tapped
        height: 60
        radius: 14
        color: tap.pressed ? "#3c6666" : "#304447"
        Accessible.name: label
        Accessible.role: Accessible.Button
        Accessible.onPressAction: tapped()
        Label {
            anchors {
                left: parent.left
                leftMargin: 18
                right: arrow.left
                verticalCenter: parent.verticalCenter
            }
            text: action.label
            elide: Text.ElideRight
        }
        Label {
            id: arrow
            anchors {
                right: parent.right
                rightMargin: 18
                verticalCenter: parent.verticalCenter
            }
            text: "↗"
            color: mobile.teal
            font.pixelSize: 21
        }
        TapHandler {
            id: tap
            onTapped: action.tapped()
        }
    }

    Layer {
        id: drawer
        visible: !!mobile.sheet && !mobile.locked
        WlrLayershell.namespace: "jesus-drawer"
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive
        color: "#80071111"
        MouseArea {
            anchors.fill: parent
            onClicked: mobile.sheet = ""
        }
        Rectangle {
            x: 10
            width: parent.width - 20
            y: mobile.sheet === "launcher" ? parent.height - height - 12 : 54
            height: contents.height + 40
            color: "#fa232e30"
            border.color: "#4487d5d3"
            radius: 22
            MouseArea {
                anchors.fill: parent
            }
            Column {
                id: contents
                x: 20
                y: 16
                spacing: 14
                width: parent.width - 40
                Item {
                    width: parent.width
                    height: 48
                    Label {
                        anchors.verticalCenter: parent.verticalCenter
                        text: mobile.sheet === "launcher" ? "Open app" : mobile.sheet === "controls" ? "Quick settings" : "Notifications"
                        font.weight: Font.DemiBold
                        font.pixelSize: 21
                    }
                    Rectangle {
                        anchors.right: parent.right
                        width: 48
                        height: 48
                        radius: 14
                        color: "#304447"
                        Accessible.name: "Dismiss"
                        Accessible.role: Accessible.Button
                        Label {
                            anchors.centerIn: parent
                            text: "×"
                            font.pixelSize: 24
                        }
                        TapHandler {
                            onTapped: mobile.sheet = ""
                        }
                    }
                }
                ListView {
                    visible: mobile.sheet === "launcher"
                    width: parent.width
                    height: Math.min(drawer.height * 0.62, contentHeight)
                    spacing: 10
                    clip: true
                    model: mobile.choices
                    delegate: LaunchRow {
                        required property var modelData
                        width: ListView.view.width
                        label: modelData.name
                        onTapped: {
                            mobile.sheet = ""
                            modelData.open()
                        }
                    }
                }
                ControlPanel {
                    visible: mobile.sheet === "controls"
                    width: parent.width
                    device: mobile.deviceState
                    mono: mobile.mono
                }
                LaunchRow {
                    visible: mobile.sheet === "controls"
                    width: parent.width
                    label: "Settings"
                    onTapped: mobile.settings()
                }
                Label {
                    text: "No notifications"
                    color: mobile.teal
                    visible: mobile.sheet === "notifications" && !notices.count
                }
                ListView {
                    id: notices
                    visible: mobile.sheet === "notifications" && count > 0
                    width: parent.width
                    height: Math.min(drawer.height * 0.65, contentHeight)
                    spacing: 10
                    clip: true
                    model: notifications.trackedNotifications
                    delegate: Rectangle {
                        id: notice
                        required property var modelData
                        width: ListView.view.width
                        height: message.height + 32
                        color: "#304447"
                        radius: 14
                        Label {
                            id: message
                            x: 16
                            y: 16
                            width: parent.width - 72
                            wrapMode: Text.Wrap
                            text: notice.modelData.summary + "\n" + notice.modelData.body
                        }
                        Label {
                            anchors.right: parent.right
                            width: 48
                            height: 48
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                            text: "×"
                            font.pixelSize: 23
                            TapHandler {
                                onTapped: notice.modelData.dismiss()
                            }
                        }
                    }
                }
            }
        }
    }

    Layer {
        visible: device.simulated && device.brightness < 100
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.namespace: "jesus-sim-backlight"
        mask: Region {}
        color: Qt.rgba(0, 0, 0, (100 - device.brightness) * 0.006)
    }

    // Visual cover only. This never starts a locker or requests account credentials.
    Layer {
        id: cover
        visible: mobile.locked
        WlrLayershell.namespace: "jesus-cover"
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive
        Item {
            id: face
            width: parent.width
            height: parent.height
            Horizon {
                anchors.fill: parent
            }
            Column {
                anchors.horizontalCenter: parent.horizontalCenter
                y: parent.height * 0.31 - height / 2
                spacing: 26
                Grid {
                    anchors.horizontalCenter: parent.horizontalCenter
                    columns: 8
                    spacing: 1
                    Repeater {
                        model: 72
                        Rectangle {
                            required property int index
                            width: 9
                            height: 9
                            color: index % 8 === 3 || index % 8 === 4 || (index >= 16 && index < 32) ? mobile.teal : "transparent"
                        }
                    }
                }
                Label {
                    text: "JesusOS"
                    font.pixelSize: 32
                    font.letterSpacing: 1.4
                    font.weight: Font.DemiBold
                }
            }
            Column {
                anchors {
                    horizontalCenter: parent.horizontalCenter
                    bottom: parent.bottom
                    bottomMargin: 30
                }
                spacing: 16
                Label {
                    text: "Swipe up"
                    color: mobile.ink
                    font.pixelSize: 15
                }
                Rectangle {
                    anchors.horizontalCenter: parent.horizontalCenter
                    width: 60
                    height: 4
                    radius: 2
                    color: mobile.teal
                }
            }
        }
        NumberAnimation {
            id: slide
            target: face
            property: "y"
            duration: 240
            easing.type: Easing.OutCubic
            onFinished: if (to < 0) {
                mobile.locked = false
                face.y = 0
            }
        }
        MouseArea {
            anchors.fill: parent
            property real start
            enabled: !slide.running
            onPressed: mouse => start = mouse.y
            onPositionChanged: mouse => {
                if (pressed)
                    face.y = Math.min(0, mouse.y - start)
            }
            onReleased: mouse => {
                slide.to = start - mouse.y > 88 ? -height : 0
                slide.start()
            }
            onCanceled: face.y = 0
        }
    }
}
