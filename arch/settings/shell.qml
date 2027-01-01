import QtQuick
import Quickshell
import Quickshell.Io

// Load the shipped state at portrait and short landscape sizes.
ShellRoot {
    id: root
    DeviceControls {
        id: phone
    }
    component Phone: FloatingWindow {
        property alias panel: panel
        implicitHeight: 700
        ControlPanel {
            id: panel
            x: 30
            width: parent.width - 60
            device: phone
            mono: "JetBrains Mono"
        }
    }
    Phone {
        id: small
        implicitWidth: 360
    }
    Phone {
        id: landscape
        implicitWidth: 640
        implicitHeight: 320
        panel.wide: true
        // Subtract the bar, title, padding, row spacing and bottom gap.
        panel.availableHeight: height - 54 - 48 - 10 - 8 - 8
    }
    Settings {
        device: phone
        mono: "JetBrains Mono"
    }
    IpcHandler {
        target: "test"
        function change(key: string, value: string): void {
            phone.change(key, JSON.parse(value))
        }
        function refresh(): void {
            phone.refresh()
        }
        function tint(value: string): void {
            MobileTheme.setTint(value)
        }
        function state(): string {
            const all = {
                tint: MobileTheme.tint,
                panelColor: MobileTheme.panel.toString(),
                panel: small.panel.height,
                width: small.panel.width,
                landscapeHeight: landscape.panel.height,
                landscapeWidth: landscape.panel.width,
                error: phone.error,
                busy: phone.busy,
                network: phone.network,
                battery: phone.battery,
                charging: phone.charging,
                hour24: phone.hour24
            }
            for (const key in phone.names)
                all[key] = phone[key]
            return JSON.stringify(all)
        }
    }
}
