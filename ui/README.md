# JesusOS look

The phone uses Rosé Pine colours, JetBrains Mono, thin borders, small corners and one accent colour.

| Path             | What it is                                                                                   |
| ---------------- | -------------------------------------------------------------------------------------------- |
| `patches/`       | One patch per platform project, for changes that resources cannot make                       |
| `vendor/`        | Installed as `vendor/jesus`: font, resource overlays, wallpaper, boot animation, home widget |
| `home/`          | Agents on the first home screen, without the theme. See its [README](home/README.md)         |
| `design/`        | Shared colours, styles and components for JesusOS apps. See its [README](design/README.md)   |
| `tools/Art.java` | Draws the wallpaper and boot animation                                                       |
| `tests/run.sh`   | Palette contrast and patch checks                                                            |

## Use

```sh
ui/tests/run.sh PLATFORM_DIRECTORY     # needs a JDK; does not write to the platform
ui/apply.sh check PLATFORM_DIRECTORY
ui/apply.sh apply PLATFORM_DIRECTORY
ui/apply.sh revert PLATFORM_DIRECTORY
```

`apply` and `revert` check every project first and change nothing if one conflicts. Then build as
usual. `vendor/lineage` inherits `vendor/jesus/jesus.mk` when it exists.

The platform patches are separate from the [Ask patches](ask/README.md). Apply both sets before building. Stage the built-in assistant and local runtime as described in [the product guide](../tools/platform/product.md). Keep the user’s AVD and its encryption keys together and cold boot without loading a snapshot or wiping data.

After changing the art, run `java ui/tools/Art.java ui/vendor`.

## What the patches do

- **SystemUI:** six exact palettes (Rosé Pine, Catppuccin, Tokyo Night, Gruvbox, Nord, Everforest),
  chosen in Wallpaper & style. Any other colour, or raised contrast, keeps stock Material You.
  Bordered modules behind the clock and system icons, and borders on tiles and notifications.
- **Window manager:** no “displaying over other apps” notice for the built-in assistant. Its
  [reply card](../apps/JesusAssistant/README.md#ask-over-any-app) already has a mark in the status bar.
- **Launcher3:** one-column app list with a prompt, numbered workspaces, a bordered dock, themed
  icons by default. Covers the 4 by 5 and 5 by 5 grids.
- **Home layout:** an overlay with the summary widget and Agents on the first screen.
  `vendor/jesus` is inherited before `vendor/extra`, so it takes priority over the plain layout in
  [home](home/README.md).
- **ThemePicker:** the six presets. **Settings:** a squarer search bar in the theme's colours.
- **Fonts:** JetBrains Mono for every system text role. Apps that ask for `sans-serif` keep it.

## Upgrading a phone that is already set up

Nothing is reset. What changes depends on what the user chose before:

| Part                                                                  | After the upgrade                                                                           |
| --------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| Font, borders, corners, bars, dock, page numbers, app list            | New look                                                                                    |
| Wallpaper                                                             | New one if the user never set a wallpaper, otherwise theirs                                 |
| Colours                                                               | Rosé Pine with the built-in wallpaper. With their own wallpaper, colours still come from it |
| A preset colour, icon shape, icon theme or light mode the user picked | Kept                                                                                        |
| Home screen icons and widgets                                         | Kept. The new layout is only used on first boot                                             |

To opt in to the rest: **Wallpaper & style** → the Rosé Pine preset for colours, and touch and hold
the home screen → **Widgets** → **System summary**. The previous T3 shortcut opens Agents. Long-press it for Settings.

## Verification

On the LineageOS 24.0 x86_64 phone, cold boot a copy of a stopped profile with the previous
assistant installed. Keep the original data and keys. Check the previous workspace and open
**Agents** from the app list. Reopen a previous T3 conversation and check both sides of a turn.
Check Settings, Quick Settings and the lock screen, then switch between light and dark mode.

On the built-in wallpaper with normal contrast and no user-selected palette, check Rosé Pine
in the Android resource table. These commands should print `#ffc4a7e7` and `#ff191724` respectively.

```sh
adb -s "$serial" shell cmd overlay lookup android android:color/system_primary_dark
adb -s "$serial" shell cmd overlay lookup android android:color/system_surface_dark
```

Test a separate, fresh profile to check the initial workspace. Keep right-to-left layouts,
TalkBack, larger font sizes and other launcher grids in the manual test plan.
