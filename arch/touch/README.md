# Touchscreen: OnePlus 8 Pro

Omarchy Mobile and the instantnoodlep port already handle touch, the on-screen
keyboard, gestures and phone-sized windows. This directory adds what they miss.

| File | Why |
| --- | --- |
| `0001-Input-s6sy761-report-BTN_TOUCH.patch` | The touch driver never sends `BTN_TOUCH`. Double tap to wake and the port's disk-unlock keypad react to nothing else. |
| `touch.lua` | Keeps touch on the phone's panel when an external display has focus. Binds Meta+Shift+Space to `jesus-t3`. |
| `jesusos-touch-setup` and its user unit | Loads `touch.lua` from the user's Hyprland config, once. |

## Use

```bash
git -C "$KERNEL_TREE" apply "$PWD/arch/touch/0001-Input-s6sy761-report-BTN_TOUCH.patch"
arch/touch/install "$ROOTFS"   # an absolute staging directory
arch/touch/check "$KERNEL_TREE"
```

The patch is made against `inumineq/linux-omarchy-mobile` at `32be2986`. The
session needs `omamobile-shell`, `omamobile-omarchy` and
`omamobile-device-instantnoodlep`. `check` needs `lua` and uses `Hyprland` when
it is installed.

## Limits

- Touch cannot wake the phone from suspend: the driver powers the controller
  off. Double tap works only while the screen is off and the system is awake.
- Taps register from x=19 to x=1413 of 1440. The back gesture takes the outer
  32 logical pixels on each side, so apps should keep small controls out of it.
