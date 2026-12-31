// Chromium on Linux shrinks its window for the on-screen keyboard but leaves a
// low field out of sight until the first key. It reads no field contents.
let height = innerHeight
addEventListener("resize", () => {
  const shrunk = innerHeight < height
  height = innerHeight
  const field = document.activeElement
  if (shrunk && field?.matches("input, textarea, [contenteditable]"))
    field.scrollIntoView({ block: "nearest" })
})
