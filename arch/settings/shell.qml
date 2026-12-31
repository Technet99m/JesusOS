import QtQuick
import Quickshell
import Quickshell.Io

// Load the shipped state with quick settings on the 360 wide phone.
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
        function state(): string {
            const all = {
                panel: small.panel.height,
                width: small.panel.width,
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
