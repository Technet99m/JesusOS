import RFB from "@novnc/novnc"
import { contact, direction, TouchSequence } from "./gestures"

const screen = document.querySelector("main")
const socket = new WebSocket("ws://" + location.host + "/display")
const rfb = new RFB(screen, socket)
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
  cancel(false)
})

// A second finger can claim the gesture until the first starts dragging
// or holding. Once committed, a second finger cancels without swiping.
const sequence = new TouchSequence()
let first, pointer, last, hold, started
let menuUntil = 0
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
// Taps stay on the pointer path for controls that ignore wl_touch, notably
// Ardia's toolbar. A drag belongs to exactly one device until lift or cancel.
function finger(action, point) {
  if (socket.readyState === WebSocket.OPEN)
    socket.send(contact(action, point, canvas.getBoundingClientRect()))
}
function cancel(remaining) {
  clearTimeout(hold)
  menuUntil = 0
  if (pointer === "touch") finger("c", last)
  else if (pointer) mouse("mouseup", last)
  sequence.cancel(remaining)
  first = pointer = undefined
}
for (const type of ["touchstart", "touchmove", "touchend", "touchcancel"]) {
  screen.addEventListener(
    type,
    (e) => {
      e.preventDefault()
      e.stopImmediatePropagation()
      const touches = Array.from(e.touches)
      if (type === "touchcancel" || (touches.length > 1 && pointer)) {
        cancel(touches.length > 0)
        return
      }
      swipe(sequence.update(touches, scale()))
      if (touches.length > 1) {
        clearTimeout(hold)
        menuUntil = 0
        first = undefined
      } else if (type === "touchstart") {
        first = last = touches[0]
        started = e.timeStamp
        // Give a second finger time to join, then let the app time its own
        // long press. A stationary finger may never send a touchmove.
        if (SIM_TOUCH)
          hold = setTimeout(() => {
            pointer = "touch"
            finger("d", first)
          }, 150)
      } else if (first) {
        const t = touches[0] ?? e.changedTouches[0]
        const end = type === "touchend"
        const moved =
          Math.hypot(t.clientX - first.clientX, t.clientY - first.clientY) > 10 * scale()
        if (moved) started = undefined
        if (!pointer) {
          if (!end && !moved) return
          clearTimeout(hold)
          pointer = SIM_TOUCH && (moved || e.timeStamp < menuUntil) ? "touch" : "mouse"
          if (pointer === "touch") finger("d", first)
          else mouse("mousedown", first)
        }
        if (pointer === "touch") {
          if (!end || t.clientX !== last.clientX || t.clientY !== last.clientY) finger("m", t)
          if (end) finger("u", t)
        } else mouse(end ? "mouseup" : "mousemove", t)
        last = t
        if (end) {
          // Chromium dismisses its text selection menu on mouse input. Keep
          // the next tap on the touchscreen after a native long press.
          menuUntil =
            pointer === "touch" && started !== undefined && e.timeStamp - started >= 500
              ? e.timeStamp + 5000
              : 0
          first = pointer = undefined
        }
      }
    },
    { capture: true, passive: false },
  )
}
