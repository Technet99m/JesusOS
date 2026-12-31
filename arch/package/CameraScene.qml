import QtQuick
import QtQuick.Shapes

// A drawn stand-in for a camera sensor. Only the simulator shows it, and the
// caption is part of every photo so none can pass for a real one.
Item {
    id: frame
    required property string mono
    property real zoom: 1
    property bool running: false
    property real time: 0
    property date now: new Date()
    readonly property real lake: 930
    width: 1080
    height: 1440
    clip: true
    onRunningChanged: now = new Date()

    FrameAnimation {
        running: frame.running
        onTriggered: {
            frame.time += Math.min(frameTime, 0.1)
            if (currentFrame % 15 === 0)
                frame.now = new Date()
        }
    }

    component Hill: Shape {
        id: hill
        property color tint
        property string outline
        ShapePath {
            strokeColor: "transparent"
            fillColor: hill.tint
            PathSvg {
                path: hill.outline
            }
        }
    }
    component Balloon: Item {
        id: balloon
        property color tint
        property color stripe
        width: 150
        height: 230
        Rectangle {
            width: 150
            height: 160
            radius: 75
            color: balloon.tint
        }
        Rectangle {
            x: 47
            width: 56
            height: 160
            radius: 28
            color: balloon.stripe
        }
        Shape {
            y: 128
            ShapePath {
                strokeColor: "#ccffe9c4"
                strokeWidth: 3
                fillColor: "transparent"
                PathSvg {
                    path: "M22 0L58 66 M128 0L92 66 M75 32V66"
                }
            }
        }
        Rectangle {
            x: 54
            y: 194
            width: 42
            height: 32
            radius: 7
            color: "#7a4a3a"
        }
    }

    Item {
        width: parent.width
        height: parent.height
        scale: frame.zoom
        Behavior on scale {
            NumberAnimation {
                duration: 180
                easing.type: Easing.OutCubic
            }
        }
        Rectangle {
            width: parent.width
            height: frame.lake
            gradient: Gradient {
                GradientStop {
                    position: 0
                    color: "#1d4a5c"
                }
                GradientStop {
                    position: 0.45
                    color: "#5fa9a8"
                }
                GradientStop {
                    position: 0.8
                    color: "#ffd9a0"
                }
                GradientStop {
                    position: 1
                    color: "#ffb48a"
                }
            }
        }
        Repeater {
            model: [
                {
                    size: 460,
                    tint: "#22fff0c8"
                },
                {
                    size: 330,
                    tint: "#40fff0c8"
                },
                {
                    size: 210,
                    tint: "#fff3cf"
                }
            ]
            Rectangle {
                required property var modelData
                width: modelData.size
                height: width
                radius: width / 2
                x: 700 - width / 2
                y: 600 - width / 2 + 14 * Math.sin(frame.time / 5)
                color: modelData.tint
            }
        }
        Repeater {
            model: 3
            Item {
                id: cloud
                required property int index
                x: (index * 470 + frame.time * (14 + index * 7)) % 1500 - 340
                y: 150 + index * 118
                scale: 1 - index * 0.2
                opacity: 0.55
                Repeater {
                    model: [[0, 40, 320, 56], [60, 0, 150, 96], [150, 18, 110, 78]]
                    Rectangle {
                        required property var modelData
                        x: modelData[0]
                        y: modelData[1]
                        width: modelData[2]
                        height: modelData[3]
                        radius: height / 2
                        color: "#dff3ee"
                    }
                }
            }
        }
        Balloon {
            x: 190 + 46 * Math.sin(frame.time / 4)
            y: 330 + 34 * Math.sin(frame.time / 2.6)
            tint: "#febc01"
            stripe: "#ffe08a"
        }
        Balloon {
            scale: 0.55
            x: 480 - 60 * Math.sin(frame.time / 5)
            y: 200 + 26 * Math.cos(frame.time / 3)
            tint: "#e8705f"
            stripe: "#ffb4ab"
        }
        Hill {
            tint: "#6fa3a2"
            outline: "M0 760L190 610L330 720L520 560L720 740L880 640L1080 780V940H0Z"
        }
        Hill {
            tint: "#3f7577"
            outline: "M0 850C160 730 300 740 450 840S760 900 860 820S1010 760 1080 790V940H0Z"
        }
        Rectangle {
            y: frame.lake
            width: parent.width
            height: parent.height - y
            gradient: Gradient {
                GradientStop {
                    position: 0
                    color: "#e6b290"
                }
                GradientStop {
                    position: 0.22
                    color: "#5a9796"
                }
                GradientStop {
                    position: 1
                    color: "#173c44"
                }
            }
        }
        Repeater {
            model: 13
            Rectangle {
                required property int index
                width: 250 - index * 9 + 60 * Math.sin(frame.time * 1.7 + index * 1.9)
                height: 5 + index * 0.6
                radius: height / 2
                x: 700 - width / 2 + 16 * Math.sin(frame.time + index)
                y: frame.lake + 18 + index * 27
                color: "#fff0c8"
                opacity: 0.75 - index * 0.045
            }
        }
        Item {
            x: (frame.time * 38 + 330) % 1500 - 260
            y: 850 + 7 * Math.sin(frame.time * 1.6)
            rotation: 2.4 * Math.sin(frame.time * 1.3)
            Hill {
                tint: "#f4fbf8"
                outline: "M112 0V188H8C52 132 88 74 112 0Z"
            }
            Hill {
                tint: "#e8705f"
                outline: "M126 30C158 88 186 138 206 188H126Z"
            }
            Hill {
                tint: "#24484c"
                outline: "M-14 200H232C214 244 186 258 160 258H50C22 258 -2 236 -14 200Z"
            }
        }
        Hill {
            tint: "#10282c"
            outline: "M0 1300C170 1240 330 1290 480 1350S820 1420 1080 1330V1440H0Z"
        }
        Repeater {
            model: 14
            Rectangle {
                required property int index
                transformOrigin: Item.Bottom
                x: 20 + index * 27
                y: 1330 - height + (index > 8 ? (index - 8) * 9 : 0)
                width: 7
                height: 110 + 70 * Math.abs(Math.sin(index * 2.3))
                radius: 4
                color: "#10282c"
                rotation: 4 * Math.sin(frame.time * 1.2 + index * 0.5) + (index % 3 - 1) * 5
            }
        }
    }
    Rectangle {
        x: 32
        y: parent.height - height - 32
        width: caption.width + 44
        height: caption.height + 24
        radius: 18
        color: "#b3142124"
        Text {
            id: caption
            anchors.centerIn: parent
            text: "SIMULATED SCENE · " + Qt.formatDateTime(frame.now, "yyyy-MM-dd HH:mm:ss")
            textFormat: Text.PlainText
            font.family: frame.mono
            font.pixelSize: 30
            color: "#ffffff"
        }
    }
}
