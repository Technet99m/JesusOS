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
        id: settings
        device: phone
        mono: "JetBrains Mono"
    }
    function findItem(item, match) {
        if (match(item))
            return item
        for (const child of item.children) {
            const found = findItem(child, match)
            if (found)
                return found
        }
    }
    function wifi(view) {
        return findItem(view, item => item instanceof SettingsToggle && item.key === "wifi")
    }
    IpcHandler {
        target: "test"
        function toggleWifi(drawer: bool): void {
            root.wifi(drawer ? small.panel : settings.contentItem).trigger()
        }
        function change(key: string, value: string): void {
            phone.change(key, JSON.parse(value))
        }
        function refresh(): void {
            phone.refresh()
        }
        function tint(value: string): void {
            MobileTheme.setTint(value)
        }
        function editTint(value: string): void {
            const field = root.findItem(settings.contentItem, item => item instanceof TextInput)
            field.text = value
            field.textEdited()
            field.accepted()
            field.focus = false
        }
        function retryTint(): void {
            root.findItem(settings.contentItem, item => item instanceof SettingsAppearance).customRow.apply()
        }
        function resumeTint(width: int, height: int): void {
            const window = settings.contentItem.Window.window
            window.width = width
            window.height = height
            root.findItem(settings.contentItem, item => item instanceof TextInput).forceActiveFocus()
        }
        function editor(): string {
            const page = settings.contentItem
            const row = root.findItem(page, item => item instanceof SettingsAppearance).customRow
            const field = root.findItem(row, item => item instanceof TextInput)
            const y = row.mapToItem(page, 0, 0).y
            return JSON.stringify({
                text: field.text,
                selected: field.selectedText,
                refused: row.refused,
                saveFailed: row.saveFailed,
                visible: field.activeFocus && y >= 0 && y + row.height <= page.height,
                height: page.height
            })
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
                drawerWifi: root.wifi(small.panel).status,
                settingsWifi: root.wifi(settings.contentItem).status,
                busy: Object.keys(phone.readers).filter(key => phone.readers[key].writing || phone.switching(key)).join(","),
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
