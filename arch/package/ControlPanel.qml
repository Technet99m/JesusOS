import QtQuick

// Quick settings. Settings.qml shows the same device state with more room.
Column {
    id: panel
    required property DeviceControls device
    required property string mono
    spacing: 10

    // Follow volume keys and radio changes while the panel is on screen.
    Timer {
        interval: 4000
        repeat: true
        triggeredOnStart: true
        running: panel.visible && !panel.device.simulated
        onTriggered: panel.device.refresh()
    }
    Repeater {
        model: ["brightness", "volume"]
        SettingsLevel {
            required property string modelData
            key: modelData
            width: panel.width
            device: panel.device
            mono: panel.mono
        }
    }
    Grid {
        columns: 2
        spacing: 10
        Repeater {
            model: ["wifi", "bluetooth", "torch", "microphone", "saver", "awake"]
            SettingsToggle {
                required property string modelData
                key: modelData
                width: (panel.width - 10) / 2
                device: panel.device
                mono: panel.mono
            }
        }
    }
    SettingsStatus {
        width: panel.width
        device: panel.device
        mono: panel.mono
    }
}
