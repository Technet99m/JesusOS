-- JesusOS touch settings for the OnePlus 8 Pro, loaded after Omarchy Mobile's
-- phone.lua. Everything else about touch and the keyboard is upstream's.

-- Keep the touchscreen on its own panel. Unbound, Hyprland maps touches to the
-- focused monitor, which is the external display once one is in use.
hl.config({ input = { touchdevice = { output = "DSI-1" } } })

-- Leave Omarchy's Meta+Space menu alone.
if o.cmd_present("jesus-t3") then
  o.bind("SUPER + SHIFT + SPACE", "Quick Chat", "/usr/bin/jesus-t3")
end

if os.getenv("JESUSOS_MOBILE") == "1" then
  dofile("/usr/lib/jesusos/mobile.lua")
end
