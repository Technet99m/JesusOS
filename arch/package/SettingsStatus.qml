import QtQuick

// Battery, or the last change the phone refused.
Text {
    required property DeviceControls device
    required property string mono
    text: device.error || (device.battery < 0 ? "Battery unavailable" : "Battery " + device.battery + "%" + (device.charging ? " · charging" : "")) + (device.simulated ? " · simulated device" : "")
    textFormat: Text.PlainText
    wrapMode: Text.Wrap
    font.family: mono
    font.pixelSize: 13
    color: device.error ? "#ffb4ab" : MobileTheme.muted
}
