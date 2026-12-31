-- squeekboard numbers its key codes in layout order. Resolve binds by its own
-- keymap, or an ordinary letter matches whatever bind owns that code (F9).
local osk = "hl-virtual-keyboard-squeekboard"
hl.device({ name = osk, resolve_binds_by_sym = true })
hl.bind("XF86Keyboard", hl.dsp.exec_cmd("quickshell ipc -p /package/shell.qml call keyboard hide"),
    { device = { inclusive = true, list = { osk } } })
hl.on("hyprland.start", function()
    hl.exec_cmd("/keyboard/osk > /run/phone/osk.log 2>&1")
end)
