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
    Image {
        id: latest
        visible: false
        cache: false
        source: camera?.photos.length ? camera.address(camera.photos[0]) : ""
    }
    IpcHandler {
        target: "test"
        function refuseOnce(): void {
            // Simulate an encoder that leaves bytes behind before failing.
            const original = camera.shot
            camera.shot = {
                url: original.url,
                saveToFile: file => {
                    camera.shot = original
                    original.saveToFile(file)
                    return false
                }
            }
        }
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
                decoded: latest.status === Image.Ready ? [latest.sourceSize.width, latest.sourceSize.height] : [],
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
