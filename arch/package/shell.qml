import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import Quickshell
import Quickshell.Io
import Quickshell.Wayland

ShellRoot {
    id: root
    property bool showing: false
    property bool keyboardWasOpen: false
    readonly property bool mobileMode: Quickshell.env("JESUSOS_MOBILE") === "1"
    readonly property bool simulated: Quickshell.env("JESUSOS_SIMULATOR") === "1"
    readonly property string uiFont: !mobileMode ? Qt.application.font.family :
        (Qt.fontFamilies().includes("JetBrains Mono") ? "JetBrains Mono" : "JetBrainsMono Nerd Font")
    readonly property bool blocked: mobileMode && (!session.item || session.item.locked || session.item.ringing || !!session.item.sheet)
    Loader {
        id: session
        active: root.mobileMode
        source: active ? "Mobile.qml" : ""
        onLoaded: {
            item.mono = root.uiFont
            item.promptOpen = Qt.binding(() => root.showing || delay.running || capture.running)
            item.cornerRequested.connect(() => root.open("corner"))
            item.shortcutRequested.connect(() => root.open("keyboard"))
        }
    }
    readonly property var phone: Quickshell.screens.find(s => s.name === "DSI-1") || Quickshell.screens[0]
    property string output: ""
    readonly property var targetScreen: Quickshell.screens.find(s => s.name === output)
    readonly property bool outputLost: mobileMode && !!output && !targetScreen
    // Never migrate a docked draft or a late screenshot onto the phone.
    onOutputLostChanged: {
        if (!outputLost) return
        delay.stop()
        if (capture.running) capture.cancelled = true
        hide()
    }
    property var chats: []
    property var current: fresh("corner")
    property var menu: []
    property string heading: ""
    onHeadingChanged: if (mobileMode && panel.visible) Qt.callLater(panel.focusPrompt)
    readonly property color ink: (root.mobileMode ? MobileTheme.ink : "#f4f1ff")
    readonly property color muted: (root.mobileMode ? MobileTheme.muted : "#b8b3c8")
    readonly property color accent: (root.mobileMode ? MobileTheme.accent : "#cdb4ff")

    function fresh(shortcut) {
        return {shortcut, title: "", draft: "", answer: "", state: "", thread: "", app: "",
                environment: "", project: "", destination: "This phone", selection: "", screen: "",
                captureFailed: false, selectionRemoved: false,
                busy: false, error: "", requestId: "", dispatching: false, run: ""}
    }
    function refresh(chat) {
        chats = chats.slice()
        if (current === chat) currentChanged()
    }
    function clearFrame(chat) {
        if (chat.screen) Quickshell.execDetached(["jesus-t3", "discard", chat.screen])
        chat.screen = ""
        refresh(chat)
    }
    function hide() {
        showing = false
        heading = ""
        menu = []
        if (!chats.includes(current) && !current.busy) clearFrame(current)
    }
    function selectChat(chat) {
        hide()
        current = chat
        entry.text = chat.draft
        showing = true
    }
    function open(gesture) {
        if (blocked) return
        if (showing) { hide(); return }
        if (capture.running || delay.running) return
        // Resolve focus before the transparent panel grabs the keyboard.
        // The screenshot delay must not change which display we capture.
        if (mobileMode) {
            const name = gesture === "corner" ? (simulated ? phone?.name : "DSI-1")
                : session.item.focusedOutput || (Quickshell.screens.length === 1 ? phone?.name : "")
            if (!name || !Quickshell.screens.some(s => s.name === name)) return
            output = name
        } else output = ""
        keyboardWasOpen = mobileMode && session.item.keyboardOpen
        current = fresh(gesture)
        entry.text = ""
        delay.start()
    }
    function present(title, options) {
        heading = title
        menu = options
        chooser.contentY = 0
        showing = true
    }
    function listChats() {
        output = ""
        const ordered = chats.slice().sort((a,b) => Number(b.state === "waiting") - Number(a.state === "waiting"))
        present("Quick Chats", ordered.map(chat => ({
            label: (chat.error ? "Retry" : chat.state === "waiting" ? "Needs input" : chat.busy ? "Working" : "Done")
                   + "   ·   " + chat.title,
            action: () => selectChat(chat)
        })))
    }
    function request(data, receive, failed) {
        const worker = processFactory.createObject(root, {payload: JSON.stringify(data), receive, failed})
        worker.running = true
    }
    Component {
        id: processFactory
        Process {
            id: job
            property string payload
            property var receive
            property var failed
            property bool received: false
            command: ["jesus-t3", "request"]
            stdinEnabled: true
            onStarted: { write(payload + "\n"); payload = "" }
            stdout: SplitParser {
                onRead: line => {
                    job.received = true
                    job.receive(JSON.parse(line))
                }
            }
            onExited: code => {
                if (code !== 0 || !received) failed()
                destroy()
            }
        }
    }
    function options(title, req, map) {
        const chat = current
        present(title, [])
        request(req, result => {
            if (current === chat && heading === title && showing)
                present(result.error || title, result.error ? [] : map(result))
        }, () => {
            if (current === chat && showing && heading === title)
                present("Could not load choices. Check T3 Code.", [])
        })
    }
    function projects(id, machine) {
        options(machine + " projects", {op:"projects", environment:id}, r => r.projects.map(project => ({
            label: project.name,
            action: () => {
                current.environment = id
                current.project = project.id
                current.destination = machine + "  /  " + project.name
                current.requestId = ""
                heading = ""
                refresh(current)
            }
        })))
    }
    function destinations() {
        options("New chat on", {op:"destinations"}, r =>
            [{id:"", name:"This phone", online:true}].concat(r.links).map(link => ({
                label: link.name + (link.online ? "" : "   ·   unavailable"),
                action: link.online ? () => projects(link.id, link.name) : null
            })))
    }
    function modelMenu(shortcut, result, resume) {
        const chat = current
        const choices = resume ? result.choices : [null].concat(result.choices)
        present(choices.length ? "Model and reasoning" : "Sign in to a provider in T3 Code", choices.map(choice => ({
            label: (JSON.stringify(result.current || null) === JSON.stringify(choice) ? "✓  " : "") +
                   (!choice ? "Use project default" : choice.model + "   ·   " +
                    (choice.options?.[0]?.value || "Default") + "   /   " + choice.instanceId),
            action: () => {
                heading = ""
                request({op:"save", shortcut, choice}, () => {
                    if (resume) submit(chat)
                    else hide()
                }, () => { chat.error = "Could not save shortcut"; refresh(chat) })
            }
        })))
    }
    function settings() {
        if (mobileMode) output = ""
        selectChat(fresh("corner"))
        const shortcuts = {corner:"Corner swipe", keyboard:"Meta + Shift + Space", home:"Home", voice:"Voice Ask"}
        present("Quick Chat shortcuts", Object.keys(shortcuts).map(shortcut => ({
            label: shortcuts[shortcut],
            action: () => {
                present("Loading models…", [])
                request({op:"settings",shortcut}, result => {
                    if (showing && heading === "Loading models…") modelMenu(shortcut, result, false)
                }, () => present("Check T3 Code sign-in", []))
            }
        })))
    }
    function submit(chat, resume = false) {
        if (chat.busy || chat.dispatching || (!resume && !chat.draft.trim())) return
        chat.busy = true
        chat.error = ""
        if (!chat.title) chat.title = chat.draft.trim().slice(0,72)
        chats = [chat].concat(chats.filter(c => c !== chat))
        refresh(chat)
        let accepted = resume
        request({op:resume ? "resume" : "turn", shortcut:chat.shortcut, text:chat.draft.trim(),
                 selection:chat.selection, app:chat.app, screen:chat.screen, project:chat.project,
                 environment:chat.environment, thread:chat.thread, requestId:chat.requestId, run:chat.run},
            event => {
                if (event.requestId) chat.requestId = event.requestId
                if (event.dispatching) chat.dispatching = true
                if (event.choices) {
                    chat.busy = false
                    chat.error = "Choose a model to continue"
                    if (chat === current && showing) modelMenu(chat.shortcut, event, true)
                }
                if (event.error) {
                    chat.error = event.error
                    chat.busy = resume
                    if (resume) reconnect.createObject(root, {chat}).start()
                }
                if (event.warning) chat.error = event.warning
                if (event.thread) {
                    if (!accepted) {
                        accepted = true
                        chat.dispatching = false
                        chat.thread = event.thread
                        chat.run = event.run
                        chat.requestId = ""
                        chat.draft = ""
                        if (current === chat) entry.text = ""
                        chat.app = ""
                        chat.selection = ""
                        chat.selectionRemoved = false
                        chat.captureFailed = false
                        clearFrame(chat)
                    }
                    chat.state = event.state
                    chat.answer = event.text
                    chat.busy = ["running","queued","preparing","starting","waiting"].includes(event.state)
                    if (event.state === "failed") chat.error = "Task failed. Open T3 Code for details."
                }
                refresh(chat)
            },
            () => {
                chat.busy = false
                if (accepted && chat.thread && chat.run && chat.state !== "completed") {
                    chat.busy = true
                    chat.error = "Reconnecting…"
                    reconnect.createObject(root,{chat}).start()
                } else if (!accepted) {
                    chat.error = chat.dispatching ? "Delivery uncertain. Check T3 before sending again." :
                        "Could not send. Check the connection or sign-in and retry."
                }
                refresh(chat)
            })
    }
    Component {
        id: reconnect
        Timer {
            required property var chat
            interval: 5000
            onTriggered: { chat.busy = false; root.submit(chat, true); destroy() }
        }
    }
    IpcHandler {
        target: "prompt"
        function prompt(): void { root.open("keyboard") }
        function settings(): void { if (!root.blocked) root.settings() }
        function ask(shortcut: string, text: string): void {
            if (root.blocked) return
            const chat = root.fresh(shortcut)
            chat.draft = text
            root.output = ""
            root.selectChat(chat)
            root.submit(chat)
        }
    }
    function captureInterrupted() {
        current.captureFailed = true
        refresh(current)
        showing = true
    }
    // Suspend the panel without dismissing its draft. Never attach a frame
    // from a capture that crossed into the cover or a ringing alert.
    onBlockedChanged: {
        if (!blocked)
            return
        if (delay.running) {
            delay.stop()
            captureInterrupted()
        }
        if (capture.running)
            capture.interrupted = true
    }
    Timer {
        id: delay
        interval: 240
        onTriggered: {
            capture.interrupted = false
            capture.cancelled = false
            capture.running = true
        }
    }
    Process {
        id: capture
        property bool interrupted: false
        property bool cancelled: false
        command: ["jesus-t3", "capture", root.mobileMode ? root.output :
                  root.current.shortcut === "keyboard" ? "focused" : "DSI-1"]
        stdout: StdioCollector { id: context; waitForEnd: true }
        onExited: code => {
            const data = code === 0 && context.text ? JSON.parse(context.text) : {}
            const mismatch = root.mobileMode && code === 0 && data.output !== root.output
            if (cancelled || interrupted || root.blocked || mismatch) {
                if (data.screen)
                    Quickshell.execDetached(["jesus-t3", "discard", data.screen])
                if (!cancelled) root.captureInterrupted()
                return
            }
            if (!root.mobileMode) root.output = data.output || ""
            // A screen retry must not restore text the user explicitly removed.
            if (root.mobileMode && root.current.selectionRemoved) data.selection = ""
            Object.assign(root.current, data)
            if (root.mobileMode) {
                // An empty workspace is normal unless the user asked for a frame.
                const requested = !!root.current.thread || root.current.captureFailed
                root.current.captureFailed = code !== 0 || (!data.screen && (!!data.app || requested))
            } else if (code !== 0 || (data.app && !data.screen))
                root.current.error = "Screen capture unavailable"
            root.refresh(root.current)
            root.showing = true
        }
    }
    PanelWindow {
        screen: root.phone
        visible: !root.blocked && !root.showing && root.chats.length > 0 && !delay.running && !capture.running
        // The space above a landscape keyboard can be shorter than the
        // floating button's bottom margin. Use the gap beside the clock
        // where it fits, otherwise stay just above the keyboard.
        readonly property bool landscape: root.mobileMode && screen.width > screen.height
        readonly property bool inBar: landscape && screen.width >= 620
        anchors { right: true; top: inBar; bottom: !inBar }
        margins { right: inBar ? 162 : 12; top: inBar ? 3 : 0; bottom: inBar ? 0 : landscape ? 12 : 108 }
        implicitWidth: root.mobileMode ? 72 : 58
        implicitHeight: 48
        color: "transparent"
        exclusionMode: root.mobileMode && !inBar ? ExclusionMode.Normal : ExclusionMode.Ignore
        WlrLayershell.namespace: "jesus-chats"
        WlrLayershell.layer: WlrLayer.Top
        Chip {
            anchors.fill: parent
            title: (root.chats.some(c => c.state === "waiting") ? "!  " : "✦  ") + root.chats.length
            onTapped: root.listChats()
        }
    }
    // Only the two bottom corners take touches while the prompt is hidden.
    component Corner: PanelWindow {
        id: corner
        required property bool rightEdge
        screen: root.phone
        visible: !root.blocked && !root.showing && (!root.mobileMode || session.item.apps.length > 0)
        anchors { bottom: true; left: !rightEdge; right: rightEdge }
        readonly property bool typing: root.mobileMode && !!session.item?.keyboardOpen
        // The keyboard scales with width, capped by the screen height.
        // Leave the entire last row, including ?123 and Return, tappable.
        implicitWidth: 40
        implicitHeight: typing ? Math.min(16, Math.floor(screen.width / 30), Math.floor(screen.height / 40)) : 36
        exclusionMode: ExclusionMode.Ignore
        color: "transparent"
        WlrLayershell.namespace: "jesus-corner"
        WlrLayershell.layer: WlrLayer.Overlay
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.None

        Item {
            anchors.fill: parent
            DragHandler {
                target: null
                property bool armed: false
                onActiveTranslationChanged: {
                    const inward = activeTranslation.x * (corner.rightEdge ? -1 : 1)
                    const up = -activeTranslation.y
                    armed = inward >= 32 && up >= 32 && inward < up * 3 && up < inward * 3
                }
                onActiveChanged: {
                    if (active) armed = false
                    else if (armed) root.open("corner")
                }
            }
        }
    }
    Corner { rightEdge: false }
    Corner { rightEdge: true }

    component Caption: Text {
        font.family: root.uiFont
    }

    component PromptCaption: Caption {
        textFormat: Text.PlainText
        color: root.accent
        font.pixelSize: card.compact ? 14 : 15
        font.weight: Font.DemiBold
        maximumLineCount: card.compact || (root.mobileMode && !root.heading) ? 2 : 1
        wrapMode: maximumLineCount > 1 ? Text.Wrap : Text.NoWrap
        elide: Text.ElideRight
    }

    component Chip: Rectangle {
        id: chip
        required property string title
        property bool wrapTitle: false
        signal tapped()
        implicitHeight: Math.min(44, card.rowHeight)
        radius: 13
        color: touch.pressed ? (root.mobileMode ? MobileTheme.pressed : "#584972") : (root.mobileMode ? MobileTheme.panel : "#393546")
        Accessible.role: Accessible.Button
        Accessible.name: title
        Accessible.onPressAction: tapped()
        Caption {
            anchors.fill: parent
            anchors.leftMargin: chip.wrapTitle ? 8 : 12
            anchors.rightMargin: anchors.leftMargin
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
            text: chip.title
            textFormat: Text.PlainText
            wrapMode: chip.wrapTitle ? Text.WordWrap : Text.NoWrap
            maximumLineCount: chip.wrapTitle ? 2 : 1
            elide: Text.ElideRight
            color: root.ink
            font.pixelSize: 14
            font.weight: Font.Medium
        }
        TapHandler { id: touch; onTapped: chip.tapped() }
    }

    function dismissPrompt() {
        if (heading && heading !== "Quick Chats" && current.draft) heading = ""
        else hide()
    }

    PanelWindow {
        id: panel
        screen: root.targetScreen || root.phone
        // Take focus before the screenshot delay. Otherwise the first keys
        // after the shortcut go into the previously focused application.
        readonly property bool waiting: root.mobileMode && !root.showing && (delay.running || (capture.running && !capture.cancelled))
        visible: !root.blocked && !root.outputLost && (root.showing || waiting)
        anchors { top: true; bottom: true; left: true; right: true }
        exclusionMode: ExclusionMode.Normal
        color: waiting ? "transparent" : (root.mobileMode ? MobileTheme.alpha(MobileTheme.tone("#071111"), 0x48 / 255) : "#48070611")
        WlrLayershell.namespace: "jesus-prompt"
        WlrLayershell.layer: WlrLayer.Top
        WlrLayershell.keyboardFocus: root.mobileMode ? WlrKeyboardFocus.Exclusive : WlrKeyboardFocus.OnDemand
        function focusPrompt() {
            if (!visible) return
            if (root.mobileMode && root.heading) chooser.forceActiveFocus()
            else if (waiting && !root.keyboardWasOpen) guard.forceActiveFocus()
            else entry.forceActiveFocus()
        }
        onVisibleChanged: if (visible) Qt.callLater(focusPrompt)
        onWaitingChanged: if (!waiting && visible) Qt.callLater(focusPrompt)

        // Keep an open OSK connected to a real text field. Otherwise forward
        // physical keys without summoning the keyboard in the screenshot.
        Item {
            id: guard
            Keys.forwardTo: [entry]
            // The disabled composer cannot handle Escape in a picker or a running chat.
            Shortcut {
                sequence: "Escape"
                enabled: root.mobileMode && panel.visible && !panel.waiting && !entry.enabled
                onActivated: root.dismissPrompt()
            }
        }
        MouseArea { anchors.fill: parent; z: 1; visible: panel.waiting }
        MouseArea { anchors.fill: parent; onClicked: if (!panel.waiting) root.hide() }

        Rectangle {
            id: card
            opacity: panel.waiting ? 0 : 1
            // A landscape keyboard may leave only two touch rows. Keep the
            // same text field mounted and focused as the columns reflow.
            readonly property bool compact: root.mobileMode && panel.height < 300 && panel.width >= 480
            readonly property bool shortActions: root.mobileMode && width < (compact ? 720 : 400)
            readonly property bool compactRetry: compact && width < 600 && root.current.captureFailed
            // A capture error uses the title slot in the two-row layout.
            readonly property bool inlineSource: compact && !!root.current.app && (root.current.captureFailed || (width < 600 && !statusLine.text))
            readonly property bool tight: root.mobileMode && !compact && panel.height < 410
            readonly property int inset: compact ? (panel.height < 108 ? 3 : 6) : tight ? 10 : 16
            readonly property int rowHeight: compact ? Math.min(48, Math.max(0, Math.floor((panel.height - 2 * inset - layout.rowSpacing) / 2))) : 48
            width: compact ? Math.min(848, parent.width - 20) : Math.min(560, parent.width - 32)
            anchors.horizontalCenter: parent.horizontalCenter
            y: Math.max(compact ? 0 : 8, (parent.height - height) * 0.40)
            height: layout.height + inset * 2
            radius: 24
            color: (root.mobileMode ? MobileTheme.alpha(MobileTheme.surface, 0xfa / 255) : "#fa24212f")
            border.color: (root.mobileMode ? MobileTheme.tone("#507476") : "#5e566f")
            Behavior on height { enabled: !card.compact; NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }
            MouseArea { anchors.fill: parent }
            GridLayout {
                id: layout
                x: card.inset
                y: card.inset
                width: parent.width - 2 * card.inset
                // Shrink a long reply before moving the composer below the keyboard.
                height: root.mobileMode && !card.compact ? Math.min(implicitHeight, Math.max(0, panel.height - 2 * card.inset - 16)) : implicitHeight
                columns: card.compact && !root.heading ? 2 : 1
                rowSpacing: card.compact ? 4 : card.tight ? 8 : 12
                columnSpacing: 8
                RowLayout {
                    id: promptTitle
                    Layout.fillWidth: true
                    Layout.maximumWidth: layout.columns === 2 ? layout.width * 0.4 : Infinity
                    PromptCaption {
                        Layout.fillWidth: true
                        Layout.leftMargin: card.compact ? 6 : 0
                        text: root.heading || (card.compact && statusLine.text)
                              || (root.current.app && !card.inlineSource ? "T3 Code   /   " + root.current.app : "T3 Code")
                    }
                    Chip {
                        visible: !root.heading && !root.simulated
                        Layout.preferredWidth: card.shortActions ? 44 : 94
                        title: card.shortActions ? "↗" : "Open  ↗"
                        Accessible.name: "Open T3 Code"
                        onTapped: {
                            Quickshell.execDetached(["jesus-t3", "open", root.current.thread, root.current.environment])
                            root.hide()
                        }
                    }
                    Chip {
                        visible: !card.compact || !!root.heading
                        Layout.preferredWidth: 44
                        title: "✕"
                        onTapped: root.dismissPrompt()
                    }
                }
                ListView {
                    id: chooser
                    visible: !!root.heading
                    Layout.fillWidth: true
                    Layout.preferredHeight: Math.min(contentHeight, panel.height * 0.48, Math.max(0, panel.height - 2 * card.inset - layout.rowSpacing - promptTitle.implicitHeight))
                    clip: true
                    spacing: 6
                    model: root.menu
                    delegate: Chip {
                        required property var modelData
                        width: chooser.width
                        title: modelData.label
                        enabled: !!modelData.action
                        opacity: enabled ? 1 : 0.5
                        onTapped: modelData.action()
                    }
                    ScrollBar.vertical: ScrollBar {}
                }
                RowLayout {
                    visible: !root.heading
                    Layout.fillWidth: true
                    Chip {
                        Layout.fillWidth: true
                        Layout.minimumWidth: card.compact ? 126 : 0
                        wrapTitle: root.mobileMode && card.rowHeight >= 40
                        title: root.simulated ? (card.width < 400 || (card.compact && root.chats.length) ? "Offline" : "Offline simulator")
                               : root.current.destination + (root.current.thread ? "" : root.mobileMode ? "\u00a0▾" : "  ▾")
                        enabled: !root.simulated && !root.current.thread && !root.current.busy && !root.current.dispatching
                        onTapped: root.destinations()
                    }
                    Chip {
                        id: reopen
                        visible: root.chats.length && !root.chats.includes(root.current)
                        Layout.preferredWidth: card.shortActions ? 84 : root.current.captureFailed ? 124 : 144
                        title: card.shortActions ? "Reopen" : root.mobileMode ? "Reopen chat" : "Reopen last chat"
                        Accessible.name: "Reopen last chat"
                        onTapped: root.selectChat(root.chats[0])
                    }
                    Chip {
                        readonly property bool retry: root.current.captureFailed
                        visible: (retry || !!root.current.thread) && !root.current.busy && !root.current.screen
                        readonly property bool shortLabel: root.mobileMode && card.width < (card.compact ? 720 : 352)
                        Layout.preferredWidth: retry ? (reopen.visible ? 72 : 138)
                                               : !root.mobileMode ? 172 : shortLabel ? 138 : 204
                        title: retry ? (reopen.visible ? "Retry" : "Retry capture")
                               : shortLabel ? "Attach screen" : "Attach current screen"
                        Accessible.name: retry ? "Retry screen capture" : "Attach current screen"
                        onTapped: {
                            if (root.mobileMode) {
                                root.output = panel.screen.name
                                root.keyboardWasOpen = session.item.keyboardOpen
                            }
                            delay.start()
                            root.showing = false
                        }
                    }
                    Chip {
                        visible: card.compact
                        Layout.preferredWidth: 44
                        title: "✕"
                        onTapped: root.dismissPrompt()
                    }
                }
                RowLayout {
                    id: contextRow
                    visible: !root.heading && !root.current.busy && (!!root.current.screen || !!root.current.selection)
                    Layout.fillWidth: true
                    Rectangle {
                        visible: !!root.current.screen
                        Layout.preferredHeight: card.compact ? card.rowHeight : 64
                        Layout.preferredWidth: 78
                        radius: 10
                        color: (root.mobileMode ? MobileTheme.tone("#142021") : "#14121c")
                        Image {
                            anchors.fill: parent
                            anchors.margins: 3
                            source: root.current.screen ? "file://" + root.current.screen : ""
                            fillMode: Image.PreserveAspectFit
                            cache: false
                            sourceSize.height: 220
                        }
                        Caption { anchors.right: parent.right; anchors.margins: 6; text: "×"; color: root.ink; font.pixelSize: 20 }
                        Accessible.name: "Remove screenshot"
                        Accessible.role: Accessible.Button
                        TapHandler { onTapped: root.clearFrame(root.current) }
                    }
                    Chip {
                        visible: !!root.current.selection
                        Layout.fillWidth: true
                        title: "×   “" + root.current.selection.replace(/\s+/g, " ") + "”"
                        onTapped: {
                            root.current.selection = ""
                            root.current.selectionRemoved = true
                            root.refresh(root.current)
                        }
                    }
                }
                Flickable {
                    id: response
                    visible: !root.heading && !!root.current.answer && (!card.compact || !contextRow.visible)
                    Layout.fillWidth: true
                    Layout.fillHeight: root.mobileMode && !card.compact
                    Layout.preferredHeight: card.compact ? card.rowHeight : Math.min(reply.implicitHeight, Math.max(64, panel.height * 0.36))
                    clip: true
                    contentHeight: reply.implicitHeight
                    boundsBehavior: Flickable.StopAtBounds
                    ScrollBar.vertical: ScrollBar {}
                    Caption {
                        id: reply
                        width: parent.width - 8
                        text: root.current.answer
                        textFormat: Text.PlainText
                        color: root.ink
                        wrapMode: Text.Wrap
                        font.pixelSize: 16
                        lineHeight: 1.25
                    }
                }
                Caption {
                    id: statusLine
                    Layout.fillWidth: true
                    visible: !card.compact && !root.heading && !!text
                    text: root.current.error || (card.compactRetry ? "No image" :
                          root.current.captureFailed ? "Screen capture unavailable" :
                          root.current.state === "waiting" ? "Open T3 Code to respond." :
                          root.current.busy ? "Working…" : "")
                    textFormat: Text.PlainText
                    color: root.muted
                    font.pixelSize: 14
                    wrapMode: Text.Wrap
                }
                RowLayout {
                    Layout.fillWidth: true
                    visible: !root.heading
                    Layout.columnSpan: contextRow.visible || response.visible ? 1 : layout.columns
                    PromptCaption {
                        visible: card.inlineSource
                        Layout.maximumWidth: parent.Layout.columnSpan === 2 ? layout.width * 0.4 : 88
                        Layout.leftMargin: 6
                        text: root.current.app
                    }
                    TextField {
                        id: entry
                        font.family: root.uiFont
                        Layout.fillWidth: true
                        Layout.preferredHeight: card.rowHeight
                        enabled: (!root.mobileMode || !root.heading) && !root.current.busy && !root.current.dispatching
                        placeholderText: root.current.thread ? "Follow up…" : "Ask anything…"
                        background: Rectangle { radius: 14; color: (root.mobileMode ? MobileTheme.field : "#181620") }
                        leftPadding: 14
                        font.pixelSize: 17
                        color: root.ink
                        placeholderTextColor: root.muted
                        onTextEdited: root.current.draft = text
                        onAccepted: if (panel.visible && !panel.waiting)
                            root.submit(root.current)
                        Keys.onEscapePressed: root.hide()
                    }
                    Chip {
                        Layout.preferredWidth: 70
                        title: "Send"
                        enabled: !root.current.busy && !root.current.dispatching && !!entry.text.trim()
                        opacity: enabled ? 1 : 0.55
                        onTapped: root.submit(root.current)
                    }
                }
            }
        }
    }
}
