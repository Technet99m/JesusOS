import QtQuick
import Quickshell
import Quickshell.Io

ShellRoot {
    id: root
    property int destroyed: 0
    CameraApp {
        id: camera
        mono: "JetBrains Mono"
        Component.onDestruction: root.destroyed++
    }
    IpcHandler {
        target: "test"
        function call(action: string): void {
            camera[action]()
        }
        function set(key: string, value: string): void {
            camera[key] = JSON.parse(value)
        }
        function resize(w: int, h: int): void {
            const window = camera.contentItem.Window.window
            window.width = w
            window.height = h
        }
        function state(): string {
            if (root.destroyed)
                return JSON.stringify({
                    destroyed: true
                })
            const {
                available,
                mode,
                left,
                error,
                photos,
                pictures
            } = camera
            const view = camera.contentItem.children.find(item => item.objectName === "viewfinder")
            return JSON.stringify({
                preview: [view.width, view.height],
                available,
                mode,
                left,
                error,
                photos,
                pictures
            })
        }
    }
}
