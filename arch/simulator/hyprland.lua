hl.monitor({ output = "", mode = "480x1056", position = "0x0", scale = 1 })
dofile("/package/mobile.lua")
dofile("/keyboard/keyboard.lua")
hl.config({
    misc = { disable_hyprland_logo = true, disable_splash_rendering = true, disable_watchdog_warning = true },
    xwayland = { enabled = false },
})

local function helper(name)
    local file = io.open("/run/phone/" .. name .. ".so")
    if file then file:close() end
    return file ~= nil
end

-- Keep native GTK dialogs in their own column and remember which window
-- opened each one. The scrolling layout may otherwise focus a neighbor.
local editor, browser = helper("chooser"), helper("picker")
if editor then hl.window_rule({ match = { class = "^gnome-text-editor$" }, tile = true }) end
if browser then
    hl.window_rule({ match = { class = "^(chromium|ardia)$", title = "^Open Files?$" }, tile = true })
end
if editor or browser then
    local parents = {}
    hl.on("window.open_early", function(window)
        local parent = hl.get_active_window()
        if not parent or parent.pid ~= window.pid then return end
        if (editor and window.class == "gnome-text-editor" and parent.class == "org.gnome.TextEditor")
            or (browser and (window.class == "chromium" or window.class == "ardia")
                and window.title:match("^Open Files?$")) then
            parents[window.address] = parent.address
        end
    end)
    hl.on("window.close", function(window)
        local parent = parents[window.address]
        if not parent then return end
        parents[window.address] = nil
        if not window.active then return end
        -- Wait for scrolling to finish its normal focus transfer on removal.
        hl.timer(function()
            hl.dispatch(hl.dsp.focus({ window = "address:" .. parent }))
        end, { timeout = 1, type = "oneshot" })
    end)
end

local function swipe(key, direction)
    local command = "quickshell ipc -p /package/shell.qml call mobile swipe " .. direction
    hl.bind(key, hl.dsp.exec_cmd(command))
    if key:sub(1, 1) == "F" then hl.bind("SHIFT + " .. key, hl.dsp.exec_cmd(command)) end
end
swipe("F9", "up")
swipe("F10", "left")
swipe("F11", "right")
swipe("F12", "down")
swipe("ALT + LEFT", "right")
swipe("ALT + RIGHT", "left")
swipe("ALT + Q", "down")
hl.bind("ALT + RETURN", hl.dsp.exec_cmd("foot -c /sim/foot.ini"))
hl.on("hyprland.start", function()
    -- Finish registering the touch device before the viewer connects.
    hl.exec_cmd("if test -p /run/phone/touch; then hyprctl plugin load /run/phone/touch.so; fi; exec wayvnc -R -u /run/phone/vnc")
    hl.exec_cmd("quickshell -p /package/shell.qml > /run/phone/mobile.log 2>&1")
end)
