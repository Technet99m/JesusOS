import QtQuick
import Quickshell
import Quickshell.Hyprland
import Quickshell.Io
import Quickshell.Wayland
import Quickshell.Services.Notifications

Scope {
    id: mobile
    property bool locked: true
    property bool promptOpen: false
    signal cornerRequested
    signal shortcutRequested
    property string sheet: ""
    readonly property var phone: Quickshell.screens.find(s => s.name === "DSI-1") || Quickshell.screens[0]
    readonly property string focusedOutput: Hyprland.focusedMonitor?.name ?? ""
    // Foreign toplevels arrive in protocol order. Keep the bar's numbers in
    // the same left-to-right order as the scrolling columns, even after an
    // app is inserted between two existing windows.
    readonly property var apps: ToplevelManager.toplevels.values.filter(app => Quickshell.screens.length === 1 || app.screens.includes(phone)).sort((a, b) => columnX(a) - columnX(b))
    readonly property var current: ToplevelManager.activeToplevel
    function columnX(app) {
        return app.HyprlandToplevel.handle?.lastIpcObject.at?.[0] ?? 0
    }
    onCurrentChanged: updateColumns.restart()
    Timer {
        id: updateColumns
        interval: 180
        onTriggered: Hyprland.refreshToplevels()
    }
    readonly property color ink: MobileTheme.ink
    readonly property color amber: "#febc01"
    readonly property color surface: MobileTheme.surface
    property string mono: "JetBrains Mono"
    Connections {
        target: Quickshell
        function onReloadCompleted() {
            Quickshell.inhibitReloadPopup()
        }
    }
    SystemClock {
        id: clock
        precision: SystemClock.Minutes
    }
    GlobalShortcut {
        appid: "jesusos"
        name: "quick-chat"
        description: "Open Quick Chat"
        onPressed: mobile.shortcutRequested()
    }
    ClockState {
        id: timekeeping
        mono: mobile.mono
        locked: mobile.locked
        hour24: device.hour24
    }
    readonly property bool ringing: timekeeping.ringing.length > 0
    Component {
        id: clockWindow
        ClockApp {
            mono: mobile.mono
            clockState: timekeeping
        }
    }
    function openClock() {
        clockWindow.createObject(mobile, {
            visible: true
        })
    }
    Component {
        id: cameraWindow
        CameraApp {
            mono: mobile.mono
        }
    }

    function swipe(direction) {
        if (locked || ringing || promptOpen || sheet)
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
            if (!mobile.sheet)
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
        readonly property bool small: width < 390 || height < 430
        WlrLayershell.namespace: "jesus-welcome"
        WlrLayershell.layer: WlrLayer.Background
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.None
        mask: Region {}
        Horizon {
            anchors.fill: parent
        }
        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            y: Math.max(64, Math.round(parent.height * 0.31 - height / 2))
            width: Math.min(parent.width - 40, 400)
            height: terminal.implicitHeight + 44
            radius: 18
            gradient: Gradient {
                GradientStop {
                    position: 0
                    color: MobileTheme.alpha(MobileTheme.tone("#31474a"), 0xa3 / 255)
                }
                GradientStop {
                    position: 1
                    color: MobileTheme.alpha(MobileTheme.tone("#19282b"), 0xc4 / 255)
                }
            }
            border.color: MobileTheme.alpha(MobileTheme.accent, 0x38 / 255)
            Column {
                id: terminal
                anchors.centerIn: parent
                spacing: 18
                Label {
                    text: "jesus@arch  ~  $  fetch"
                    color: MobileTheme.accent
                    font.weight: Font.DemiBold
                    font.pixelSize: backdrop.small ? 14 : 16
                }
                Row {
                    spacing: backdrop.small ? 16 : 32
                    Label {
                        text: "   ##   \n   ##   \n########\n########\n   ##   \n   ##   \n   ##   \n   ##   \n   ##   "
                        color: mobile.amber
                        font.pixelSize: backdrop.small ? 14 : 17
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
                                font.pixelSize: backdrop.small ? 13 : 16
                            }
                        }
                        Row {
                            spacing: 5
                            topPadding: 5
                            Repeater {
                                model: [MobileTheme.line.toString(), MobileTheme.accent.toString(), MobileTheme.highlight.toString(), "#ffda94", "#febc01", "#ffb4ab"]
                                Rectangle {
                                    required property string modelData
                                    width: backdrop.small ? 16 : 21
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
                    color: MobileTheme.accent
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
        // The bar is already mapped when the padlock is tapped. Take
        // focus immediately while the compositor maps the cover.
        WlrLayershell.keyboardFocus: mobile.locked ? WlrKeyboardFocus.Exclusive : WlrKeyboardFocus.None
        MouseArea {
            anchors.fill: parent
            z: 1
            property point start
            property bool dragged: false
            function outsideTap(mouse) {
                return Math.hypot(mouse.x - start.x, mouse.y - start.y) >= 12
            }
            onPressed: mouse => {
                start = Qt.point(mouse.x, mouse.y)
                dragged = false
            }
            // Retracting a drawer pull onto the padlock isn't a tap.
            onPositionChanged: mouse => {
                if (pressed && outsideTap(mouse))
                    dragged = true
            }
            onReleased: mouse => {
                if (mobile.locked || mobile.ringing || mobile.sheet)
                    return
                if (start.y <= bar.height && !dragged && !outsideTap(mouse)) {
                    const row = start.x < width / 2 ? indicators : buttons
                    const target = row.childAt(start.x - row.x, row.height / 2)
                    if (!mobile.promptOpen && !target && start.x >= timeLabel.x - 8 && start.x <= timeLabel.x + timeLabel.width + 8) {
                        mobile.openClock()
                        return
                    }
                    if (!mobile.promptOpen || target === keyboardButton || target?.modelData === "lock")
                        target?.trigger?.()
                } else if (mobile.promptOpen) {
                    return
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
            // The instantnoodlep portrait overlay puts the camera at x=112..195
            // in a 1440×3168 panel. Scale only this bar on matching phone outputs.
            readonly property real panelScale: {
                if (!device.simulated && mobile.phone.name !== "DSI-1")
                    return 0
                const scale = width / 1440
                return Math.abs(3168 * scale - mobile.phone.height) <= 1 ? scale : 0
            }
            readonly property int capacity: width < 350 ? 1 : width < 456 ? 2 : 3
            width: parent.width
            height: 54
            color: mobile.surface
            Rectangle {
                // The hidden drawer's ListView can defer updates until it opens.
                visible: notifications.trackedNotifications.values.length > 0
                // Center between the 24px side inset and the camera.
                x: bar.panelScale ? Math.round((24 + 112) / 2 * bar.panelScale - width / 2) : 36
                y: 24
                width: 7
                height: 7
                radius: 4
                color: mobile.amber
            }
            Row {
                id: indicators
                x: Math.max(48, Math.ceil(195 * bar.panelScale) + 4)
                anchors.verticalCenter: parent.verticalCenter
                spacing: 2
                Repeater {
                    model: Math.min(bar.capacity, mobile.apps.length)
                    Rectangle {
                        required property int index
                        readonly property int number: index + Math.max(0, mobile.apps.indexOf(mobile.current) - bar.capacity + 1)
                        readonly property var app: mobile.apps[number]
                        readonly property bool focused: app === mobile.current
                        width: bar.width < 410 ? 40 : 44
                        height: 38
                        radius: 9
                        color: focused ? MobileTheme.alpha(MobileTheme.accent, 0x33 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x10 / 255)
                        border.color: focused ? MobileTheme.alpha(MobileTheme.accent, 0x66 / 255) : MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
                        Behavior on color {
                            ColorAnimation {
                                duration: 150
                            }
                        }
                        Label {
                            anchors.centerIn: parent
                            text: number + 1
                            color: MobileTheme.accent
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
                    color: MobileTheme.accent
                    font.pixelSize: 23
                }
            }
            Label {
                id: timeLabel
                Accessible.name: "Open Clock"
                Accessible.role: Accessible.Button
                Accessible.onPressAction: mobile.openClock()
                readonly property real leftEdge: indicators.x + indicators.width
                readonly property bool compact: buttons.x - leftEdge < 98
                anchors.verticalCenter: parent.verticalCenter
                x: Math.max(leftEdge + 8, Math.min((bar.width - width) / 2, buttons.x - width - 12))
                horizontalAlignment: Text.AlignHCenter
                text: Qt.formatDateTime(clock.date, device.hour24 ? "HH:mm" : compact ? "h:mm\nap" : "h:mm ap")
                font.pixelSize: compact ? 14 : 16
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
                KeyboardButton {
                    id: keyboardButton
                    keyboard: osk
                    visible: osk.available && (mobile.apps.length || mobile.promptOpen)
                }
                Repeater {
                    model: ["lock", "new"]
                    Rectangle {
                        required property string modelData
                        width: 46
                        height: 40
                        radius: 10
                        color: MobileTheme.alpha(MobileTheme.accent, 0x10 / 255)
                        border.color: MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
                        Accessible.role: Accessible.Button
                        Accessible.name: modelData === "lock" ? "Lock screen" : "Open app"
                        Label {
                            anchors.centerIn: parent
                            visible: parent.modelData === "new"
                            text: "+"
                            font.pixelSize: 24
                            color: MobileTheme.accent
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
                                border.color: MobileTheme.accent
                            }
                            Rectangle {
                                y: 7
                                width: 16
                                height: 12
                                radius: 3
                                color: MobileTheme.tone("#304043")
                                border.width: 2
                                border.color: MobileTheme.accent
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

    readonly property bool keyboardOpen: osk.open
    Keyboard {
        id: osk
        // A manually raised keyboard can outlive the last app. The welcome
        // surface has neither a text field nor a keyboard toggle.
        readonly property bool hasTarget: mobile.sheet ? mobile.sheet === "launcher" : mobile.promptOpen || mobile.apps.length > 0
        blocked: mobile.locked || mobile.ringing || !hasTarget
    }
    DeviceControls {
        id: device
    }
    // Quickshell leaves an existing owner in place and retries on release.
    // Attach immediately so alerts arriving during reload are tracked too.
    NotificationServer {
        id: notifications
        bodySupported: true
        actionsSupported: true
        onNotification: notification => notification.tracked = true
    }
    // The server doesn't expose registration status. Follow name changes
    // for the empty drawer without listening to notification actions.
    Process {
        running: true
        environment: ({
                LC_ALL: "C.UTF-8"
            })
        command: ["gdbus", "monitor", "--session", "--dest", "org.freedesktop.Notifications", "--object-path", "/"]
        stdout: SplitParser {
            onRead: line => {
                if (!line.startsWith("The name org.freedesktop.Notifications "))
                    return
                if (ownerCheck.running)
                    ownerCheck.pending = true
                else
                    ownerCheck.running = true
            }
        }
    }
    Process {
        id: ownerCheck
        property bool ours: false
        property bool pending: false
        command: ["gdbus", "call", "--session", "--dest", "org.freedesktop.DBus", "--object-path", "/org/freedesktop/DBus", "--method", "org.freedesktop.DBus.GetConnectionUnixProcessID", "org.freedesktop.Notifications"]
        stdout: StdioCollector {
            id: owner
        }
        onExited: {
            // A handoff can overlap the PID query.
            if (pending) {
                pending = false
                running = true
                return
            }
            ours = Number(owner.text.match(/uint32 (\d+)/)?.[1]) === Quickshell.processId
        }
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
    Process {
        id: ardia
        property bool installed: false
        running: !device.simulated
        command: ["test", "-x", (Quickshell.env("JESUSOS_ARDIA") || "/usr") + "/bin/ardia"]
        onExited: code => installed = code === 0
    }
    readonly property var choices: {
        const entries = [
            {
                name: "Camera",
                keywords: "photo picture",
                glyph: "M4 7H8L10 4H14L16 7H20V19H4Z M8.5 13a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0",
                open: () => cameraWindow.createObject(mobile, {
                        visible: true
                    })
            },
            {
                name: "Clock",
                keywords: "alarm timer stopwatch",
                glyph: "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0 M12 6V12L16 14",
                open: () => mobile.openClock()
            },
            {
                name: "Settings",
                keywords: "brightness volume sound display",
                glyph: "M3 6H7 M11 6H21 M3 12H14 M18 12H21 M3 18H6 M10 18H21 M7 6a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M14 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M6 18a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
                open: () => mobile.settings()
            }
        ]
        if (device.simulated) {
            if (Quickshell.env("JESUSOS_ARDIA")) {
                entries.push({
                    name: "Browser",
                    keywords: "Ardia web internet",
                    glyph: "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0 M2 12H22 M12 2C6 6 6 18 12 22C18 18 18 6 12 2",
                    open: () => Quickshell.execDetached(["/sim/ardia/browser", "launch", MobileTheme.pressed.toString()])
                })
            }
            entries.push({
                name: "Telegram",
                detail: "Offline",
                keywords: "chat messages",
                glyph: "M3 11L21 3L17 21L11 16L8 19V14Z M8 14L16 8L11 16",
                open: () => Quickshell.execDetached(["/package/telegram/jesus-telegram"])
            })
            if (DesktopEntries.applications.values.some(app => app.id === "org.gnome.TextEditor")) {
                entries.push({
                    name: "Text Editor",
                    keywords: "write notes",
                    glyph: "M5 3H14L19 8V21H5Z M14 3V8H19 M9 12H15 M9 16H14",
                    open: () => Quickshell.execDetached(["env", "GSK_RENDERER=cairo", "gnome-text-editor", "--standalone"])
                })
            }
            entries.push({
                name: "Terminal",
                keywords: "foot shell",
                glyph: "M3 5H21V19H3Z M7 9L10 12L7 15 M13 15H17",
                open: () => Quickshell.execDetached(["foot", "-c", "/sim/foot.ini"])
            })
        } else {
            for (const app of DesktopEntries.applications.values) {
                if (app.noDisplay || app.id === "org.omamobile.Settings")
                    continue
                if (app.id === (ardia.installed ? "ardia" : "org.jesusos.Browser"))
                    continue
                entries.push({
                    name: app.name,
                    keywords: [app.genericName, ...app.keywords].join(" "),
                    open: () => app.execute()
                })
            }
        }
        return entries.sort((a, b) => a.name.localeCompare(b.name))
    }

    component LaunchRow: Rectangle {
        id: action
        required property string label
        signal tapped
        height: 60
        radius: 14
        color: tap.pressed ? MobileTheme.pressed : MobileTheme.panel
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
            color: MobileTheme.accent
            font.pixelSize: 21
        }
        TapHandler {
            id: tap
            onTapped: action.tapped()
        }
    }

    Layer {
        id: drawer
        // With little space above the keyboard, put search beside Cancel
        // and scroll the matches sideways.
        readonly property bool compact: mobile.sheet === "launcher" && height < 280
        readonly property bool wide: mobile.sheet !== "launcher" && width >= 600 && width > height
        readonly property int padding: compact ? (height < 108 ? 3 : 6) : wide ? 5 : 16
        exclusionMode: mobile.sheet === "launcher" ? ExclusionMode.Normal : ExclusionMode.Ignore
        visible: !!mobile.sheet && !mobile.locked
        WlrLayershell.namespace: "jesus-drawer"
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive
        color: MobileTheme.alpha(MobileTheme.tone("#071111"), 0x80 / 255)
        MouseArea {
            anchors.fill: parent
            onClicked: mobile.sheet = ""
        }
        Rectangle {
            x: 10
            width: parent.width - 20
            y: mobile.sheet === "launcher" ? parent.height - height - (drawer.compact ? 0 : 12) : 54
            height: contents.height + (drawer.compact || drawer.wide ? 2 * drawer.padding : 40)
            color: MobileTheme.alpha(MobileTheme.surface, 0xfa / 255)
            border.color: MobileTheme.alpha(MobileTheme.accent, 0x44 / 255)
            radius: 22
            MouseArea {
                anchors.fill: parent
            }
            Rectangle {
                id: dismiss
                anchors.right: parent.right
                anchors.rightMargin: 20
                y: contents.y
                z: 1
                width: drawer.compact ? 88 : 48
                height: drawer.compact ? launcher.fieldHeight : 48
                radius: 14
                color: MobileTheme.panel
                Accessible.name: "Dismiss"
                Accessible.role: Accessible.Button
                Label {
                    anchors.centerIn: parent
                    text: drawer.compact ? "Cancel" : "×"
                    font.pixelSize: drawer.compact ? 16 : 24
                }
                TapHandler {
                    onTapped: mobile.sheet = ""
                }
            }
            Column {
                id: contents
                // Leave a small gap below the sheet. On wide displays the
                // Settings action shares the title row instead of the footer.
                readonly property int availableHeight: drawer.height - 54 - 2 * drawer.padding - drawerTitle.height - spacing - 8
                x: 20
                y: drawer.padding
                spacing: drawer.wide ? 8 : 14
                width: parent.width - 40
                Item {
                    id: drawerTitle
                    visible: !drawer.compact
                    width: parent.width
                    height: 48
                    LaunchRow {
                        id: openSettings
                        visible: drawer.wide && mobile.sheet === "controls"
                        anchors.right: parent.right
                        anchors.rightMargin: dismiss.width + 8
                        width: 158
                        height: parent.height
                        label: "Settings"
                        onTapped: mobile.settings()
                    }
                    Column {
                        anchors.verticalCenter: parent.verticalCenter
                        width: parent.width - dismiss.width - 8 - (openSettings.visible ? openSettings.width + 8 : 0)
                        Label {
                            text: mobile.sheet === "launcher" ? "Open app" : mobile.sheet === "controls" ? "Quick settings" : "Notifications"
                            font.weight: Font.DemiBold
                            font.pixelSize: 21
                        }
                        SettingsStatus {
                            visible: drawer.wide && mobile.sheet === "controls"
                            width: parent.width
                            device: mobile.deviceState
                            mono: mobile.mono
                        }
                    }
                }
                Launcher {
                    id: launcher
                    dismissWidth: dismiss.width
                    visible: mobile.sheet === "launcher"
                    width: parent.width
                    compact: drawer.compact
                    availableHeight: drawer.height - (compact ? 2 * drawer.padding : 136)
                    mono: mobile.mono
                    entries: mobile.choices
                    onLaunch: app => {
                        mobile.sheet = ""
                        app.open()
                    }
                    onCancel: mobile.sheet = ""
                }
                Flickable {
                    visible: mobile.sheet === "controls"
                    width: parent.width
                    height: Math.min(contentHeight, drawer.wide ? contents.availableHeight : drawer.height - 242)
                    contentHeight: controls.height
                    boundsBehavior: Flickable.StopAtBounds
                    clip: true
                    onVisibleChanged: contentY = 0
                    ControlPanel {
                        id: controls
                        wide: drawer.wide
                        availableHeight: contents.availableHeight
                        width: parent.width
                        device: mobile.deviceState
                        mono: mobile.mono
                    }
                }
                LaunchRow {
                    visible: !drawer.wide && mobile.sheet === "controls"
                    width: parent.width
                    label: "Settings"
                    onTapped: mobile.settings()
                }
                Label {
                    width: parent.width
                    wrapMode: Text.Wrap
                    text: ownerCheck.ours ? "No notifications" : "Another service handles notifications"
                    color: MobileTheme.accent
                    visible: mobile.sheet === "notifications" && !notices.count
                }
                NotificationList {
                    id: notices
                    visible: mobile.sheet === "notifications" && count > 0
                    width: parent.width
                    availableHeight: drawer.wide ? contents.availableHeight : drawer.height - 170
                    mono: mobile.mono
                    model: notifications.trackedNotifications
                    onInvoked: mobile.sheet = ""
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
        color: MobileTheme.tone("#101d20")
        WlrLayershell.namespace: "jesus-cover"
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.Exclusive
        // Keep the backdrop opaque even during a canceled swipe.
        Horizon {
            anchors.fill: parent
        }
        Item {
            id: face
            width: parent.width
            height: parent.height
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
                            color: index % 8 === 3 || index % 8 === 4 || (index >= 16 && index < 32) ? MobileTheme.accent : "transparent"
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
                    color: MobileTheme.accent
                }
            }
        }
        NumberAnimation {
            id: slide
            target: face
            property: "y"
            duration: 240
            easing.type: Easing.OutCubic
            onFinished: {
                if (to < 0 && !mobile.ringing)
                    mobile.locked = false
                face.y = 0
            }
        }
        MouseArea {
            anchors.fill: parent
            property point start
            enabled: !slide.running && !mobile.ringing
            onPressed: mouse => start = Qt.point(mouse.x, mouse.y)
            onPositionChanged: mouse => {
                if (pressed)
                    face.y = Math.min(0, mouse.y - start.y)
            }
            onReleased: mouse => {
                const up = start.y - mouse.y
                const across = Math.abs(mouse.x - start.x)
                // Reserve the same diagonal range as the Quick Chat corners.
                const corner = start.y >= height - 36 && (start.x <= 40 || start.x >= width - 40)
                const diagonal = corner && across >= 32 && up < 3 * across
                slide.to = up > 88 && up >= 2 * across && !diagonal ? -height : 0
                slide.start()
            }
            onCanceled: face.y = 0
        }
    }
}
