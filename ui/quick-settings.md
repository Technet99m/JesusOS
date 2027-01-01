# Quick Settings on a phone

Swipe down from the right half of the status bar to expand Quick Settings. Start on the left for notifications. The center line belongs to the right half. The starting side stays in effect as you drag, including across the center. The split uses the full display width in the current orientation. A cutout or right-to-left text does not move it.

**Status bar → Quick pulldown** in Settings lets you pick Left, Right or Off. New profiles start on Right. Earlier builds stored Off as a value even for people who never changed the default. Upgrades keep that value, so select Right once if both sides still open notifications. The shortcut applies on the unlocked single shade. Keyguard, split shade, TalkBack touch exploration, two-finger expansion and pointer shortcuts keep their existing behavior.

## Controls

The expanded shade puts media volume beside the default brightness control. Drag either track directly. Volume uses SystemUI’s audio slider, including its accessibility actions, current output and media restrictions. It stays at the top if you move brightness to the bottom or hide it.

Tap the pencil to arrange and resize tiles. Fresh layouts start with two wide connectivity tiles and compact controls for common tasks, including rotation, battery saver, dark theme and screen recording. Available tiles depend on hardware and policy. Upgrades preserve your list, order and tile sizes. The shorter rows also apply to existing layouts.

## Verification

Run `ui/tests/run.sh PLATFORM_DIRECTORY` for the gesture boundary, palette and patch round-trip checks. If the older theme is already applied, revert it with its matching checkout before applying the new version. Use the [product build instructions](../tools/platform/product.md) and a disposable emulator profile. Keep a stopped backup of the original profile, its encryption key and its matching system image together.

1. On a new profile verify Right. On an upgrade check that the prior selection and a previously moved tile survived. Test Off and Left, then restore Right.
2. From a closed shade on a 720-pixel-wide display, swipe from x=359, 360 and 361 near the top to below the middle. Only the first should show notifications. Repeat from each side crossing the midpoint early. Repeat after rotation, using the new width. Avoid the cutout itself.
3. Rotate to landscape. On the 1280 × 720 phone, both pulls open the two-pane shade. Verify that both tile rows, the page dots and the whole pencil are visible without scrolling. Open the editor and return without changing the layout.
4. In expanded Quick Settings drag the media track down and up. Verify the media level changes without opening a dialog. With playback idle, the first hardware key press may just open the volume panel. Press again after a second while the panel is still visible. Confirm the media level changes and the inline slider follows. Switch to a second output if available and check again. Restore the original output and level. Check brightness separately.
5. Check two-finger expansion and TalkBack slider adjustment. On a locked profile verify the right swipe grants no extra access to protected settings. Reboot and verify the user’s layout and pull-down side again.
