import QtQuick
import QtQuick.Controls

// The shell's global tint. Settings keeps the hex row above the keyboard.
Rectangle {
    id: appearance
    required property string mono
    readonly property alias typing: hex.activeFocus
    readonly property alias customRow: custom
    signal saveFailed
    readonly property var tints: [
        {
            name: "Glass Green",
            hex: MobileTheme.defaultTint
        },
        {
            name: "Leaf",
            hex: "#a3d69a"
        },
        {
            name: "Honey",
            hex: "#e8c872"
        },
        {
            name: "Coral",
            hex: "#f5ac8c"
        },
        {
            name: "Rose",
            hex: "#f2a3b8"
        },
        {
            name: "Orchid",
            hex: "#dba6e8"
        },
        {
            name: "Iris",
            hex: "#b3aef5"
        },
        {
            name: "Sky",
            hex: "#8fc1f2"
        }
    ]
    readonly property string current: tints.find(tint => tint.hex === MobileTheme.tint)?.name ?? "Custom"
    // Leaving the field also closes the on-screen keyboard.
    function choose(tint) {
        hex.focus = false
        const saved = MobileTheme.setTint(tint)
        hex.text = tint
        hex.edited = !saved
        custom.saveFailed = !saved
        if (!saved)
            saveFailed()
    }
    height: content.height + 32
    radius: 16
    color: MobileTheme.panel
    border.color: MobileTheme.alpha(MobileTheme.accent, 0x24 / 255)
    Column {
        id: content
        x: 16
        y: 16
        width: parent.width - 32
        spacing: 12
        Item {
            width: parent.width
            height: 42
            Column {
                anchors.verticalCenter: parent.verticalCenter
                spacing: 3
                Text {
                    text: "Global tint"
                    font.family: appearance.mono
                    font.pixelSize: 16
                    color: MobileTheme.ink
                }
                Text {
                    text: appearance.current + " · " + MobileTheme.tint
                    font.family: appearance.mono
                    font.pixelSize: 13
                    color: MobileTheme.muted
                }
            }
            Rectangle {
                anchors {
                    right: parent.right
                    verticalCenter: parent.verticalCenter
                }
                width: 52
                height: 32
                radius: 10
                color: MobileTheme.tint
                border.color: MobileTheme.alpha(MobileTheme.ink, 0.35)
            }
        }
        Grid {
            id: swatches
            width: parent.width
            columns: width < 384 ? 4 : 8
            rowSpacing: 4
            Repeater {
                model: appearance.tints
                Item {
                    id: swatch
                    required property var modelData
                    readonly property bool selected: modelData.hex === MobileTheme.tint
                    function trigger() {
                        appearance.choose(modelData.hex)
                    }
                    width: swatches.width / swatches.columns
                    height: 56
                    activeFocusOnTab: true
                    Keys.onSpacePressed: trigger()
                    Keys.onReturnPressed: trigger()
                    Accessible.role: Accessible.RadioButton
                    Accessible.name: modelData.name
                    Accessible.checkable: true
                    Accessible.checked: selected
                    Accessible.onPressAction: trigger()
                    Accessible.onToggleAction: trigger()
                    Rectangle {
                        anchors.centerIn: parent
                        width: 50
                        height: 50
                        radius: 25
                        color: tap.pressed ? MobileTheme.pressed : "transparent"
                        border.width: swatch.selected || swatch.activeFocus ? 2 : 0
                        border.color: swatch.activeFocus ? "#febc01" : MobileTheme.ink
                    }
                    Rectangle {
                        anchors.centerIn: parent
                        width: 38
                        height: 38
                        radius: 19
                        color: swatch.modelData.hex
                        // A check mark, drawn so it stays crisp in any font.
                        Item {
                            visible: swatch.selected
                            anchors.centerIn: parent
                            anchors.verticalCenterOffset: -2
                            width: 10
                            height: 18
                            rotation: 45
                            Rectangle {
                                anchors.bottom: parent.bottom
                                width: parent.width
                                height: 3
                                color: MobileTheme.accentInk
                            }
                            Rectangle {
                                anchors.right: parent.right
                                width: 3
                                height: parent.height
                                color: MobileTheme.accentInk
                            }
                        }
                    }
                    TapHandler {
                        id: tap
                        onTapped: swatch.trigger()
                    }
                }
            }
        }
        ClockButton {
            id: reset
            width: parent.width
            height: 48
            mono: appearance.mono
            label: "Reset to Glass Green"
            size: 15
            enabled: MobileTheme.tint !== MobileTheme.defaultTint
            onTapped: appearance.choose(MobileTheme.defaultTint)
            activeFocusOnTab: true
            Keys.onSpacePressed: tapped()
            Keys.onReturnPressed: tapped()
            border.width: activeFocus ? 2 : 1
            border.color: activeFocus ? "#febc01" : MobileTheme.line
        }
        // The hint sits above the field, so the keyboard never covers it.
        Column {
            id: custom
            // "#abc", "abcdef" and "#ABCDEF" all work. Anything else is "".
            readonly property string value: {
                const digits = hex.text.trim().replace(/^#/, "").toLowerCase()
                if (/^[0-9a-f]{3}$/.test(digits))
                    return "#" + digits.replace(/./g, "$&$&")
                return /^[0-9a-f]{6}$/.test(digits) ? "#" + digits : ""
            }
            property bool refused: false
            property bool saveFailed: false
            function apply() {
                refused = !value
                if (value)
                    appearance.choose(value)
            }
            width: parent.width
            spacing: 8
            Text {
                width: parent.width
                text: custom.refused ? "Use 3 or 6 hex digits" : custom.saveFailed ? "Tint not saved" : "Custom hex color"
                font.family: appearance.mono
                font.pixelSize: 13
                color: custom.refused || custom.saveFailed ? "#ffb4ab" : MobileTheme.muted
            }
            Row {
                width: parent.width
                spacing: 8
                TextField {
                    id: hex
                    // Keep unfinished input local when another window changes the tint.
                    property bool edited: false
                    width: parent.width - apply.width - 8
                    height: 48
                    leftPadding: 48
                    rightPadding: 12
                    verticalAlignment: TextInput.AlignVCenter
                    maximumLength: 16
                    inputMethodHints: Qt.ImhNoPredictiveText | Qt.ImhNoAutoUppercase
                    placeholderText: "#rrggbb"
                    placeholderTextColor: MobileTheme.muted
                    font.family: appearance.mono
                    font.pixelSize: 16
                    color: MobileTheme.ink
                    selectionColor: MobileTheme.accent
                    selectedTextColor: MobileTheme.accentInk
                    Accessible.name: "Custom hex color"
                    Component.onCompleted: text = MobileTheme.tint
                    onTextEdited: edited = text !== MobileTheme.tint
                    onTextChanged: custom.refused = custom.saveFailed = false
                    onAccepted: custom.apply()
                    // Select the saved color for replacement, never a resumed draft.
                    onActiveFocusChanged: if (activeFocus && !edited)
                        Qt.callLater(selectAll)
                    background: Rectangle {
                        radius: 12
                        color: MobileTheme.field
                        border.width: hex.activeFocus ? 2 : 1
                        border.color: custom.refused ? "#ffb4ab" : hex.activeFocus ? MobileTheme.accent : MobileTheme.line
                    }
                    Rectangle {
                        x: 12
                        anchors.verticalCenter: parent.verticalCenter
                        width: 24
                        height: 24
                        radius: 12
                        color: custom.value || "transparent"
                        border.color: MobileTheme.alpha(MobileTheme.ink, 0.35)
                    }
                }
                ClockButton {
                    id: apply
                    width: 88
                    height: 48
                    mono: appearance.mono
                    label: custom.saveFailed ? "Retry" : "Apply"
                    name: custom.saveFailed ? "Retry saving tint" : "Apply custom color"
                    size: 15
                    primary: custom.value !== "" && custom.value !== MobileTheme.tint
                    onTapped: custom.apply()
                    activeFocusOnTab: true
                    Keys.onSpacePressed: tapped()
                    Keys.onReturnPressed: tapped()
                    border.width: activeFocus ? 2 : 1
                    border.color: activeFocus ? "#febc01" : MobileTheme.line
                }
            }
        }
    }
    Connections {
        target: MobileTheme
        function onTintChanged() {
            if (!hex.edited || hex.text === MobileTheme.tint) {
                hex.edited = false
                custom.saveFailed = false
                hex.text = MobileTheme.tint
            }
        }
    }
}
