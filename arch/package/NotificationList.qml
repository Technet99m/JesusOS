import QtQuick
import Quickshell.Services.Notifications

ListView {
    id: list
    required property string mono
    required property real availableHeight
    signal invoked
    // Let ListView finish remeasuring variable-height rows after a removal
    // before resizing its viewport, which can change contentHeight again.
    Binding on height {
        delayed: true
        value: Math.min(list.availableHeight, list.contentHeight)
    }
    spacing: 10
    clip: true
    boundsBehavior: Flickable.StopAtBounds

    delegate: Rectangle {
        id: notice
        required property Notification modelData
        width: ListView.view.width
        height: textColumn.height + 28
        color: MobileTheme.panel
        radius: 14
        border.color: MobileTheme.alpha(MobileTheme.accent, 0x38 / 255)
        Accessible.name: (modelData?.summary || "")
        DragHandler {
            id: swipe
            yAxis.enabled: false
            // A canceled touch also loses its grab. Only a real release
            // can dismiss a notification, even past the swipe threshold.
            onGrabChanged: (transition, point) => {
                if (transition === PointerDevice.GrabExclusive)
                    snap.stop()
                else if (transition === PointerDevice.UngrabExclusive) {
                    if (point.state === EventPoint.Released && Math.abs(notice.x) >= notice.width * 0.35)
                        notice.modelData?.dismiss()
                    else
                        snap.restart()
                }
            }
            onCanceled: snap.restart()
        }
        NumberAnimation on x {
            id: snap
            running: false
            to: 0
            duration: 160
            easing.type: Easing.OutCubic
        }
        Column {
            id: textColumn
            x: 16
            y: 14
            width: parent.width - 64
            spacing: 6
            Text {
                width: parent.width
                font.family: list.mono
                font.pixelSize: 13
                color: MobileTheme.accent
                textFormat: Text.PlainText
                elide: Text.ElideRight
                text: notice.modelData?.appName || ""
                visible: !!text
            }
            Text {
                width: parent.width
                text: (notice.modelData?.summary || "")
                textFormat: Text.PlainText
                color: MobileTheme.ink
                font.family: list.mono
                font.pixelSize: 16
                font.weight: Font.DemiBold
                wrapMode: Text.Wrap
            }
            Text {
                visible: !!text
                width: parent.width
                text: notice.modelData?.body || ""
                textFormat: Text.PlainText
                color: MobileTheme.tone("#c4dbd8")
                font.family: list.mono
                font.pixelSize: 15
                wrapMode: Text.Wrap
            }
            Repeater {
                model: notice.modelData?.actions ?? []
                Rectangle {
                    id: action
                    required property var modelData
                    width: textColumn.width
                    height: 48
                    radius: 10
                    color: tap.pressed ? MobileTheme.pressed : MobileTheme.surface
                    Accessible.name: caption.text
                    Accessible.role: Accessible.Button
                    Accessible.onPressAction: trigger()
                    function trigger() {
                        modelData?.invoke()
                        list.invoked()
                    }
                    Text {
                        id: caption
                        anchors.centerIn: parent
                        width: parent.width - 20
                        horizontalAlignment: Text.AlignHCenter
                        font.family: list.mono
                        font.pixelSize: 15
                        color: MobileTheme.accent
                        textFormat: Text.PlainText
                        elide: Text.ElideRight
                        text: action.modelData?.text || "Open"
                    }
                    TapHandler {
                        id: tap
                        onTapped: action.trigger()
                    }
                }
            }
        }
        Text {
            anchors.right: parent.right
            width: 48
            height: 48
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
            font.family: list.mono
            font.pixelSize: 22
            color: MobileTheme.ink
            text: "×"
            Accessible.name: "Dismiss " + (notice.modelData?.summary || "")
            Accessible.role: Accessible.Button
            Accessible.onPressAction: notice.modelData?.dismiss()
            TapHandler {
                onTapped: notice.modelData?.dismiss()
            }
        }
    }
}
