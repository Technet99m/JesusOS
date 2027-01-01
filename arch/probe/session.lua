hl.monitor({ output = "DSI-1", mode = "preferred", position = "auto", scale = 3 })
hl.config({
    debug = { disable_logs = false, enable_stdout_logs = true },
    misc = { disable_hyprland_logo = true, disable_splash_rendering = true, disable_hyprland_guiutils_check = true },
    ecosystem = { no_update_news = true, no_donation_nag = true },
    xwayland = { enabled = false },
})
-- Reuse the phone mappings without loading the full desktop's autostart.
o = {
    cmd_present = function(name) return name == "jesus-t3" end,
    bind = function(key, description, command)
        hl.bind(key, hl.dsp.exec_cmd(command), { description = description })
    end,
}
dofile("/usr/share/jesusos/hypr/touch.lua")
dofile("/keyboard/keyboard.lua")
hl.on("hyprland.start", function() hl.exec_cmd("/session clients") end)
