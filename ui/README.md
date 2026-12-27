# JesusOS look

The phone uses Rosé Pine colours, JetBrains Mono, thin borders, small corners and one accent colour.

| Path             | What it is                                                                                   |
| ---------------- | -------------------------------------------------------------------------------------------- |
| `patches/`       | One patch per platform project, for changes that resources cannot make                       |
| `vendor/`        | Installed as `vendor/jesus`: font, resource overlays, wallpaper, boot animation, home widget |
| `home/`          | T3 Code on the first home screen, without the theme. See its [README](home/README.md)        |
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
- **Launcher3:** one-column app list with a prompt, numbered workspaces, a bordered dock, themed
  icons by default. Covers the 4 by 5 and 5 by 5 grids.
- **Home layout:** an overlay with the summary widget, T3 Code and Agents on the first screen.
  `vendor/jesus` is inherited before `vendor/extra`, so it should replace the plain layout in
  [home](home/README.md). Confirm that in the first combined build.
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
the home screen → **Widgets** → **System summary**. Agents and T3 Code are in the app list.

## Status

The patches have not been compiled or booted yet. Check these in the first build:

- The Quick Settings clock sat too far right in some runs of the preview, and not in others.
- Workspace numbers may fade out like the dots they replace.
- Right-to-left layout, TalkBack, and font scale at 200%.
