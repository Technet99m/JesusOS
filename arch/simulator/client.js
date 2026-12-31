import RFB from "@novnc/novnc"
import { direction, TouchSequence } from "./gestures"

const screen = document.querySelector("main")
const rfb = new RFB(screen, "ws://" + location.host + "/display")
rfb.scaleViewport = true
rfb.showDotCursor = true
rfb.addEventListener("disconnect", () => {
  screen.textContent = "Disconnected. Reload to reconnect."
})

// VNC has a pointer, no touchscreen. Reserve F9–F12 inside the nested
// compositor to send the same four actions as the phone's touch adapter.
const canvas = screen.querySelector("canvas")
const scale = () => canvas.getBoundingClientRect().width / canvas.width
function swipe(action) {
  const i = ["up", "left", "right", "down"].indexOf(action)
  if (i >= 0) rfb.sendKey(0xffc6 + i, "F" + (9 + i))
}

let drag
for (const type of ["mousedown", "mousemove", "mouseup"]) {
  window.addEventListener(
    type,
    (e) => {
      if (type === "mousedown" && e.target === canvas && e.shiftKey) drag = e
      if (!drag) return
      e.stopImmediatePropagation()
      e.preventDefault()
      if (type === "mouseup") {
        swipe(direction(drag, e, scale()))
        drag = undefined
      }
    },
    true,
  )
}
window.addEventListener("blur", () => {
  drag = undefined
})

// Defer a single pointer until a tap or real movement. A second finger
// before that point claims the gesture and sends no click to the app.
const sequence = new TouchSequence()
let first, pointer, last
function mouse(type, touch) {
  canvas.dispatchEvent(
    new MouseEvent(type, {
      view: window,
      bubbles: true,
      cancelable: true,
      clientX: touch.clientX,
      clientY: touch.clientY,
      buttons: type === "mouseup" ? 0 : 1,
    }),
  )
}
for (const type of ["touchstart", "touchmove", "touchend", "touchcancel"]) {
  screen.addEventListener(
    type,
    (e) => {
      e.preventDefault()
      e.stopImmediatePropagation()
      const touches = Array.from(e.touches)
      if (type === "touchcancel") {
        if (pointer) mouse("mouseup", last)
        sequence.cancel(touches.length > 0)
        first = pointer = undefined
        return
      }
      if (touches.length > 1 && pointer) {
        mouse("mouseup", last)
        pointer = false
        sequence.cancel()
      }
      swipe(sequence.update(touches, scale()))
      if (touches.length > 1) {
        first = undefined
      } else if (type === "touchstart") {
        first = last = touches[0]
      } else if (first) {
        const t = touches[0] ?? e.changedTouches[0]
        if (
          !pointer &&
          (type === "touchend" ||
            Math.hypot(t.clientX - first.clientX, t.clientY - first.clientY) > 10 * scale())
        ) {
          mouse("mousedown", first)
          pointer = true
        }
        last = t
        if (pointer) mouse(type === "touchend" ? "mouseup" : "mousemove", t)
        if (type === "touchend") first = pointer = undefined
      }
    },
    { capture: true, passive: false },
  )
}
