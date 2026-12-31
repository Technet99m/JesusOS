// Chromium on Linux can leave a low field below the keyboard until the first
// key. A rotation can also put a visible field behind a sticky site header.
let height = innerHeight
addEventListener("resize", () => {
  const shrunk = innerHeight < height
  height = innerHeight
  const field = document.activeElement
  if (!field?.matches("input, textarea, [contenteditable]")) return
  if (shrunk) field.scrollIntoView({ block: "nearest" })

  // Check the field's geometry only. Keep native caret scrolling in charge
  // when the editor is taller than the viewport.
  const box = field.getBoundingClientRect()
  const y = box.top + box.height / 2
  if (box.height > innerHeight || y < 0 || y >= innerHeight) return
  const front = document.elementFromPoint(box.left + box.width / 2, y)
  if (front && !field.contains(front))
    field.scrollIntoView({ block: y < innerHeight / 2 ? "end" : "start" })
})
