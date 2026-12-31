import QtQuick

// Quick settings. Settings.qml shows the same device state with more room.
Column {
    id: panel
    required property DeviceControls device
    required property string mono
    property bool wide: false
    property real availableHeight: 0
    spacing: !wide ? 10 : availableHeight < 210 ? 4 : 8

    // Follow volume keys and radio changes while the panel is on screen.
    Timer {
        interval: 4000
        repeat: true
        triggeredOnStart: true
        running: panel.visible && !panel.device.simulated
        onTriggered: panel.device.refresh()
    }
    Grid {
        id: levels
        columns: panel.wide ? 2 : 1
        spacing: panel.spacing
        Repeater {
            model: ["brightness", "volume"]
            SettingsLevel {
                required property string modelData
                key: modelData
                width: (panel.width - (levels.columns - 1) * levels.spacing) / levels.columns
                device: panel.device
                mono: panel.mono
            }
        }
    }
    Grid {
        id: tiles
        columns: panel.wide ? 3 : 2
        spacing: panel.spacing
        Repeater {
            model: ["wifi", "bluetooth", "torch", "microphone", "saver", "awake"]
            SettingsToggle {
                required property string modelData
                key: modelData
                width: (panel.width - (tiles.columns - 1) * tiles.spacing) / tiles.columns
                // Keep two rows reachable without shrinking below a touch target.
                height: panel.wide ? Math.max(48, Math.min(62, (panel.availableHeight - levels.height - 2 * panel.spacing) / 2)) : 62
                device: panel.device
                mono: panel.mono
            }
        }
    }
    SettingsStatus {
        visible: !panel.wide
        width: panel.width
        device: panel.device
        mono: panel.mono
    }
}
