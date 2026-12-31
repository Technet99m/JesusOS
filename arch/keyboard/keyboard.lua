-- squeekboard numbers its key codes in layout order. Resolve binds by its own
-- keymap, or an ordinary letter matches whatever bind owns that code (F9).
local osk = "hl-virtual-keyboard-squeekboard"
hl.device({ name = osk, resolve_binds_by_sym = true })
hl.bind("XF86Keyboard", hl.dsp.exec_cmd("quickshell ipc -p /package/shell.qml call keyboard hide"),
    { device = { inclusive = true, list = { osk } } })

local function orientation()
    local monitor = hl.get_monitors()[1]
    return monitor and monitor.width > monitor.height and "landscape" or "portrait"
end

local current
hl.on("hyprland.start", function()
    current = orientation()
    hl.exec_cmd("/keyboard/osk " .. current .. " > /run/phone/osk.log 2>&1")
end)
hl.on("monitor.layout_changed", function()
    local updated = orientation()
    if current ~= updated then
        current = updated
        hl.exec_cmd("/keyboard/osk " .. current .. " resize >> /run/phone/osk.log 2>&1")
    end
end)
