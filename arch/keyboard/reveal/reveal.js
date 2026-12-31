// A fixed composer can stay on screen while wrapping hides its last line.
// Only scroll the editor. Never change its contents or selection.
function revealCaret(field, box) {
  if (field.scrollHeight <= field.clientHeight) return
  if (field.localName === "textarea") {
    // Chromium exposes offsets but no caret rectangle inside a textarea.
    if (field.selectionStart === field.textLength) field.scrollTop = field.scrollHeight
    return
  }
  if (!field.isContentEditable) return
  const selection = document.getSelection()
  if (!selection?.isCollapsed || !selection.rangeCount || !field.contains(selection.anchorNode))
    return
  let caret = selection.getRangeAt(0).getBoundingClientRect()
  // An empty paragraph after Enter has a line box but no range rectangle.
  if (!caret.height) caret = selection.anchorNode.getBoundingClientRect?.()
  if (!caret?.height || caret.height > field.clientHeight) return
  const top = box.top + field.clientTop
  const bottom = top + field.clientHeight
  if (caret.bottom > bottom) field.scrollTop += caret.bottom - bottom
  else if (caret.top < top) field.scrollTop -= top - caret.top
}

// Chromium on Linux can leave a low field below the keyboard until the first
// key. A rotation can also put a visible field behind a sticky site header.
let height = innerHeight
addEventListener("resize", () => {
  const shrunk = innerHeight < height
  height = innerHeight
  const field = document.activeElement
  if (!field?.matches("input, textarea, [contenteditable]")) return
  if (shrunk) field.scrollIntoView({ block: "nearest" })

  const box = field.getBoundingClientRect()
  revealCaret(field, box)
  const y = box.top + box.height / 2
  if (box.height > innerHeight || y < 0 || y >= innerHeight) return
  const front = document.elementFromPoint(box.left + box.width / 2, y)
  if (front && !field.contains(front))
    field.scrollIntoView({ block: y < innerHeight / 2 ? "end" : "start" })
})
