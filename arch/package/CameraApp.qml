import QtCore
import QtQuick
import QtQuick.Shapes
import Quickshell
import Quickshell.Io

FloatingWindow {
    id: app
    required property string mono
    // The phone has no camera driver yet, so only the simulator has a source.
    readonly property bool available: Quickshell.env("JESUSOS_SIMULATOR") === "1"
    // live, counting, taking, review, saving or photos
    property string mode: "live"
    property int delay: 0
    property int left: 0
    property bool grid: false
    property real zoom: 1
    property var shot: null
    property string error: ""
    property var photos: []
    readonly property string pictures: decodeURIComponent(StandardPaths.writableLocation(StandardPaths.PicturesLocation).toString().replace(/^file:\/\//, ""))
    title: "Camera"
    color: MobileTheme.tone("#142124")
    implicitWidth: 440
    implicitHeight: 860
    // Finish a save that has already started.
    property bool closing: false
    onClosed: {
        if (mode === "saving")
            closing = true
        else
            destroy()
    }
    Component.onCompleted: list.running = true

    function shutter() {
        if (!available)
            return
        if (mode === "counting") {
            mode = "live"
        } else if (mode === "live") {
            notice.visible = false
            if (!delay)
                return take()
            left = delay
            mode = "counting"
        }
    }
    function take() {
        mode = "taking"
        flash.restart()
        if (!scene.item.grabToImage(result => {
            shot = result
            error = ""
            mode = "review"
        }))
            failed()
    }
    function failed() {
        mode = "live"
        notice.show("Couldn't take the photo. Try again.")
    }
    function retake() {
        if (mode !== "review")
            return
        shot = null
        error = ""
        mode = "live"
    }
    function keep() {
        if (mode !== "review")
            return
        keepTaps.restart()
        error = ""
        mode = "saving"
        const name = "IMG_" + Qt.formatDateTime(new Date(), "yyyyMMdd_HHmmss_zzz") + ".png"
        folder.partial = pictures + "/." + name
        move.target = pictures + "/" + name
        folder.running = true
    }
    function saved(ok) {
        if (ok) {
            shot = null
            mode = "live"
            notice.show("Saved to Pictures")
            list.running = true
        } else {
            error = "Couldn't save. Check storage."
            mode = "review"
        }
        if (closing)
            destroy()
    }
    function address(file) {
        return "file://" + file.split("/").map(encodeURIComponent).join("/")
    }

    // Write a hidden file first. An interrupted save never looks like a photo.
    // timeout also turns a missing tool into a normal failed exit.
    Process {
        id: folder
        property string partial
        command: ["timeout", "10", "mkdir", "-p", "--", app.pictures]
        onExited: code => {
            if (code !== 0)
                return app.saved(false)
            if (!app.shot.saveToFile(partial)) {
                discard.running = true
                return
            }
            move.running = true
        }
    }
    Process {
        id: move
        property string target
        // A short write can leave a nonempty file. Check the complete PNG
        // IEND chunk (zero length, type and CRC) before publishing it.
        command: ["timeout", "20", "sh", "-c", 'sync "$1" && test "$(tail -c 12 "$1" | od -An -tx1)" = " 00 00 00 00 49 45 4e 44 ae 42 60 82" && mv -T -- "$1" "$2"', "sh", folder.partial, target]
        onExited: code => {
            if (code === 0)
                app.saved(true)
            else
                discard.running = true
        }
    }
    Process {
        id: discard
        command: ["timeout", "10", "rm", "--", folder.partial]
        onExited: app.saved(false)
    }
    Process {
        id: list
        command: ["timeout", "10", "find", app.pictures, "-maxdepth", "1", "-type", "f", "-name", "IMG_*.png"]
        stdout: StdioCollector {
            onStreamFinished: app.photos = text.split("\n").filter(file => file).sort().reverse()
        }
    }
    Timer {
        // The shutter and timer sit under Keep after a fast save. Don't
        // interpret the rest of a double tap as a new camera action.
        id: keepTaps
        interval: Qt.styleHints.mouseDoubleClickInterval
    }
    Timer {
        interval: 1000
        repeat: true
        running: app.mode === "counting"
        onTriggered: if (--app.left <= 0)
            app.take()
    }

    component Label: Text {
        font.family: app.mono
        font.pixelSize: 16
        color: MobileTheme.ink
        textFormat: Text.PlainText
    }

    // Keep the same 3:4 capture through a turn. In landscape, reserve a
    // column for controls so the preview can use the full window height.
    readonly property bool wide: width >= 460 && width > height
    readonly property real controlsWidth: wide ? Math.max(320, Math.min(480, width * 0.52)) : Math.min(width, 480)
    readonly property real controlX: wide ? (width - controlsWidth) : (width - controlsWidth) / 2
    readonly property bool reviewing: mode === "review" || mode === "saving"
    readonly property bool finding: !reviewing && mode !== "photos"

    Item {
        id: top
        z: 1
        x: app.wide ? app.controlX + 16 : 16
        width: (app.wide ? app.controlsWidth : parent.width) - 32
        height: 64
        Row {
            visible: app.finding && app.available
            anchors.verticalCenter: parent.verticalCenter
            spacing: 10
            Rectangle {
                anchors.verticalCenter: parent.verticalCenter
                width: 9
                height: 9
                radius: 5
                color: "#febc01"
            }
            Label {
                text: "Simulated camera"
                font.pixelSize: 15
            }
        }
        Label {
            visible: !app.finding || !app.available
            anchors.verticalCenter: parent.verticalCenter
            x: app.mode === "photos" ? 60 : 0
            text: app.reviewing ? "Keep this photo?" : app.mode === "photos" ? "Photos" : "Camera"
            font.pixelSize: 19
            font.weight: Font.DemiBold
        }
        CameraButton {
            visible: app.mode === "photos"
            anchors.verticalCenter: parent.verticalCenter
            mono: app.mono
            name: "Back to camera"
            glyph: "M15 5L8 12L15 19"
            onTapped: app.mode = "live"
        }
        Label {
            visible: app.mode === "photos"
            anchors {
                right: parent.right
                verticalCenter: parent.verticalCenter
            }
            text: (album.currentIndex + 1) + " of " + album.count
            color: MobileTheme.muted
            font.pixelSize: 15
        }
        CameraButton {
            visible: app.finding && app.available
            anchors {
                right: parent.right
                verticalCenter: parent.verticalCenter
            }
            mono: app.mono
            name: app.grid ? "Hide grid" : "Show grid"
            active: app.grid
            glyph: "M4 4H20V20H4Z M9.3 4V20 M14.7 4V20 M4 9.3H20 M4 14.7H20"
            onTapped: app.grid = !app.grid
        }
    }

    Rectangle {
        id: view
        objectName: "viewfinder"
        readonly property real areaWidth: app.wide ? app.controlX : parent.width
        readonly property real areaHeight: app.wide ? parent.height : Math.max(0, parent.height - top.height - 196)
        width: Math.round(Math.min(areaWidth, areaHeight * 0.75))
        height: Math.round(width / 0.75)
        x: Math.round((areaWidth - width) / 2)
        y: app.wide ? Math.round((areaHeight - height) / 2) : top.height + Math.max(0, Math.round((parent.height - top.height - height - 236) / 3))
        color: MobileTheme.tone("#0d1719")

        Loader {
            id: scene
            active: app.available
            visible: app.finding
            scale: view.width / 1080
            transformOrigin: Item.TopLeft
            sourceComponent: CameraScene {
                mono: app.mono
                zoom: app.zoom
                running: app.visible && app.finding && !!Window.window?.active
            }
        }
        Repeater {
            model: app.finding && app.grid && app.available ? 4 : 0
            Rectangle {
                required property int index
                readonly property bool upright: index < 2
                x: upright ? Math.round(view.width * (index + 1) / 3) : 0
                y: upright ? 0 : Math.round(view.height * (index - 1) / 3)
                width: upright ? 1 : view.width
                height: upright ? view.height : 1
                color: "#80ffffff"
            }
        }
        Image {
            anchors.fill: parent
            visible: app.reviewing
            source: app.shot ? app.shot.url : ""
            cache: false
            smooth: true
        }
        Column {
            visible: !app.available && app.mode !== "photos"
            readonly property bool compact: view.height < 244
            anchors.centerIn: parent
            width: parent.width - (app.wide ? 12 : 64)
            spacing: app.wide ? 6 : 18
            Shape {
                visible: !parent.compact
                anchors.horizontalCenter: parent.horizontalCenter
                width: 72
                height: 72
                ShapePath {
                    strokeColor: MobileTheme.accent
                    fillColor: "transparent"
                    strokeWidth: 3.5
                    capStyle: ShapePath.RoundCap
                    joinStyle: ShapePath.RoundJoin
                    PathSvg {
                        path: "M27 18H45L51 27H60Q66 27 66 33V54Q66 60 60 60H33 M20 27H12Q6 27 6 33V54Q6 60 12 60H18 M27 48A13 13 0 0 1 32 32 M49 43A13 13 0 0 0 42 31 M12 9L63 66"
                    }
                }
            }
            Label {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                text: "Camera unavailable"
                font.pixelSize: parent.compact ? 17 : 20
                font.weight: Font.DemiBold
            }
            Label {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                text: "JesusOS can't use this phone's cameras yet."
                color: MobileTheme.muted
                font.pixelSize: 15
                lineHeight: parent.compact ? 1.1 : 1.3
            }
        }
        ListView {
            id: album
            anchors.fill: parent
            visible: app.mode === "photos"
            clip: true
            orientation: ListView.Horizontal
            snapMode: ListView.SnapOneItem
            highlightRangeMode: ListView.StrictlyEnforceRange
            highlightMoveDuration: 0
            boundsBehavior: Flickable.StopAtBounds
            model: visible ? app.photos : []
            delegate: Item {
                id: page
                required property string modelData
                width: album.width
                height: album.height
                Image {
                    id: photo
                    anchors.fill: parent
                    asynchronous: true
                    fillMode: Image.PreserveAspectFit
                    sourceSize: Qt.size(1080, 1440)
                    source: app.address(page.modelData)
                }
                Label {
                    anchors.centerIn: parent
                    visible: photo.status === Image.Error
                    width: parent.width - 16
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.Wrap
                    text: "Can't open this photo"
                    color: MobileTheme.muted
                }
            }
        }
        Label {
            visible: app.mode === "counting"
            anchors.centerIn: parent
            text: app.left
            font.pixelSize: 144
            font.weight: Font.Light
            color: "#ffffff"
            style: Text.Outline
            styleColor: "#66142124"
        }
        Rectangle {
            id: flash
            anchors.fill: parent
            color: "#ffffff"
            opacity: 0
            function restart() {
                fade.restart()
            }
            NumberAnimation {
                id: fade
                target: flash
                property: "opacity"
                from: 0.8
                to: 0
                duration: 260
            }
        }
        // Round the corners. The software renderer only clips to rectangles.
        Rectangle {
            anchors {
                fill: parent
                margins: -24
            }
            radius: 48
            color: "transparent"
            border.width: 24
            border.color: app.color
        }
        Rectangle {
            id: notice
            visible: false
            anchors {
                horizontalCenter: parent.horizontalCenter
                top: parent.top
                topMargin: 16
            }
            width: Math.min(parent.width - 32, message.implicitWidth + 36)
            height: message.height + 24
            radius: 18
            color: MobileTheme.alpha(MobileTheme.tone("#142124"), 0xe6 / 255)
            border.color: MobileTheme.alpha(MobileTheme.accent, 0x44 / 255)
            Accessible.role: Accessible.AlertMessage
            Accessible.name: message.text
            function show(text) {
                message.text = text
                visible = true
                hide.restart()
            }
            Label {
                id: message
                anchors.centerIn: parent
                width: Math.min(implicitWidth, view.width - 68)
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                font.pixelSize: 15
            }
            Timer {
                id: hide
                interval: 2600
                onTriggered: notice.visible = false
            }
        }
    }

    // The software renderer lets shapes in a zoomed scene paint past its clip.
    Repeater {
        model: [Qt.rect(0, 0, app.width, view.y), Qt.rect(0, view.y + view.height, app.width, app.height), Qt.rect(0, 0, view.x, app.height), Qt.rect(view.x + view.width, 0, app.width, app.height)]
        Rectangle {
            required property rect modelData
            x: modelData.x
            y: modelData.y
            width: modelData.width
            height: modelData.height
            color: app.color
        }
    }

    Item {
        id: bottom
        x: app.controlX
        y: app.wide ? top.height : view.y + view.height
        width: app.controlsWidth
        height: parent.height - y

        Column {
            visible: app.finding
            anchors.centerIn: parent
            width: parent.width
            spacing: Math.max(12, Math.min(28, (bottom.height - 132) / 3))
            Rectangle {
                anchors.horizontalCenter: parent.horizontalCenter
                visible: app.available
                width: lenses.width
                height: 48
                radius: 24
                color: MobileTheme.tone("#1d2e31")
                Row {
                    id: lenses
                    Repeater {
                        model: [1, 2, 3]
                        CameraButton {
                            required property int modelData
                            width: 64
                            mono: app.mono
                            label: modelData + "×"
                            name: "Zoom " + modelData + "×"
                            active: app.zoom === modelData
                            color: active ? MobileTheme.tone("#2f5254") : "transparent"
                            border.width: active ? 1 : 0
                            enabled: app.mode === "live"
                            opacity: 1
                            onTapped: app.zoom = modelData
                        }
                    }
                }
            }
            Item {
                width: parent.width
                height: 84
                Rectangle {
                    id: last
                    x: 32
                    anchors.verticalCenter: parent.verticalCenter
                    width: 60
                    height: 60
                    radius: 18
                    color: MobileTheme.tone("#263a3d")
                    border.color: MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
                    enabled: app.photos.length > 0 && app.mode === "live"
                    opacity: app.photos.length ? 1 : 0.35
                    Accessible.role: Accessible.Button
                    Accessible.name: "Photos"
                    Accessible.onPressAction: open()
                    function open() {
                        if (!enabled)
                            return
                        notice.visible = false
                        app.mode = "photos"
                        album.positionViewAtBeginning()
                    }
                    Shape {
                        visible: !recent.visible
                        anchors.centerIn: parent
                        width: 24
                        height: 24
                        ShapePath {
                            strokeColor: MobileTheme.ink
                            fillColor: "transparent"
                            strokeWidth: 1.8
                            capStyle: ShapePath.RoundCap
                            joinStyle: ShapePath.RoundJoin
                            PathSvg {
                                path: "M4 4H20V20H4Z M4 16L9 11L13 15L16 12L20 16"
                            }
                        }
                    }
                    Image {
                        id: recent
                        anchors {
                            fill: parent
                            margins: 6
                        }
                        visible: status === Image.Ready
                        asynchronous: true
                        fillMode: Image.PreserveAspectCrop
                        sourceSize.width: 144
                        source: app.photos.length ? app.address(app.photos[0]) : ""
                    }
                    Rectangle {
                        anchors.fill: parent
                        visible: recent.visible
                        radius: parent.radius
                        color: "transparent"
                        border.width: 6
                        border.color: parent.color
                    }
                    TapHandler {
                        onTapped: last.open()
                    }
                }
                Rectangle {
                    id: release
                    anchors.centerIn: parent
                    width: 84
                    height: 84
                    radius: 42
                    color: "transparent"
                    border.width: 4
                    border.color: MobileTheme.ink
                    opacity: app.available ? 1 : 0.35
                    enabled: app.available
                    Accessible.role: Accessible.Button
                    Accessible.name: app.mode === "counting" ? "Cancel timer" : "Take photo"
                    Accessible.onPressAction: app.shutter()
                    Rectangle {
                        readonly property bool stop: app.mode === "counting"
                        anchors.centerIn: parent
                        width: stop ? 32 : press.pressed ? 58 : 66
                        height: width
                        radius: stop ? 8 : width / 2
                        color: stop ? "#febc01" : press.pressed ? MobileTheme.accent : MobileTheme.ink
                        Behavior on width {
                            NumberAnimation {
                                duration: 90
                            }
                        }
                    }
                    TapHandler {
                        id: press
                        enabled: !keepTaps.running
                        gesturePolicy: TapHandler.ReleaseWithinBounds
                        onTapped: app.shutter()
                    }
                }
                CameraButton {
                    visible: app.available
                    x: parent.width - width - 26
                    anchors.verticalCenter: parent.verticalCenter
                    width: 72
                    height: 60
                    radius: 18
                    mono: app.mono
                    label: app.delay ? app.delay + "s" : ""
                    name: app.delay ? "Timer " + app.delay + " seconds" : "Timer off"
                    active: app.delay > 0
                    enabled: app.mode !== "counting"
                    glyph: "M4.5 13a7.5 7.5 0 1 0 15 0a7.5 7.5 0 1 0 -15 0 M12 13V9 M9.5 2.5H14.5"
                    onTapped: if (!keepTaps.running)
                        app.delay = app.delay === 0 ? 3 : app.delay === 3 ? 10 : 0
                }
            }
        }

        Column {
            visible: app.reviewing
            anchors.centerIn: parent
            width: parent.width - 40
            spacing: 18
            Label {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                text: app.error || (app.mode === "saving" ? "Saving…" : "Keep saves it to Pictures")
                color: app.error ? "#ffb4ab" : MobileTheme.muted
                font.pixelSize: 15
            }
            Row {
                id: decide
                width: parent.width
                spacing: 12
                CameraButton {
                    width: (decide.width - 12) / 2
                    height: 60
                    mono: app.mono
                    label: "Retake"
                    enabled: app.mode === "review"
                    onTapped: app.retake()
                }
                CameraButton {
                    width: (decide.width - 12) / 2
                    height: 60
                    mono: app.mono
                    label: "Keep"
                    primary: true
                    enabled: app.mode === "review"
                    onTapped: app.keep()
                }
            }
        }

        Label {
            visible: app.mode === "photos"
            anchors.centerIn: parent
            width: parent.width - 40
            horizontalAlignment: Text.AlignHCenter
            elide: Text.ElideMiddle
            text: (app.photos[album.currentIndex] ?? "").split("/").pop()
            color: MobileTheme.muted
            font.pixelSize: 14
        }
    }
}
