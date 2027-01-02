# JesusOS look

The phone uses Rosé Pine colours, JetBrains Mono, thin borders, small corners and one accent colour.

| Path             | What it is                                                                                    |
| ---------------- | --------------------------------------------------------------------------------------------- |
| `patches/`       | One patch per platform project, for changes that resources cannot make                        |
| `vendor/`        | Installed as `vendor/jesus`: font, resource overlays, wallpaper, boot animation, home widgets |
| `home/`          | Agents on the first home screen, without the theme. See its [README](home/README.md)          |
| `design/`        | Shared colours, styles and components for JesusOS apps. See its [README](design/README.md)    |
| `tools/Art.java` | Draws wallpaper, boot animation, recovery and fastbootd artwork                               |
| `tests/run.sh`   | Palette contrast, widgets, branding and patch checks                                          |

## Use

```sh
ui/tests/run.sh PLATFORM_DIRECTORY     # uses a JDK and Python 3 on isolated copies
ui/apply.sh check PLATFORM_DIRECTORY
ui/apply.sh apply PLATFORM_DIRECTORY
ui/apply.sh revert PLATFORM_DIRECTORY
```

`apply` and `revert` check every project first and change nothing if one conflicts. Then build as
usual. `vendor/lineage` inherits `vendor/jesus/jesus.mk` when it exists.

The platform patches are separate from the [Ask patches](ask/README.md). Apply both sets before building. Stage the built-in assistant and local runtime as described in [the product guide](../tools/platform/product.md). Keep the user’s AVD and its encryption keys together and cold boot without loading a snapshot or wiping data.

After changing the art, run `java ui/tools/Art.java ui/vendor`.

## Product branding

Use the same JDK and manifest checkout for apply, check and revert. Before updating an existing theme, revert it with its original checkout. The script checks recovery and fastbootd artwork against the synced Git revision before installing the new images. Revert checks the generated files before restoring the originals.

The default strings live in the platform patches so Android also generates the test locales from JesusOS text. [The overlay generator](tools/branding.py) reads each translation separately and installs only the selected labels, graphics and help links under `vendor/jesus/branding`. Settings reads the version and update titles from the platform resource package. The legal page, statistics consent and privacy link still identify the upstream provider. Copyright, license notices and contributor credits remain with their original projects.

The OnePlus model, build fingerprint, package and resource IDs, `ro.lineage.*` properties and private update directory are unchanged. The Updater patch leaves the feed URL alone, including when a private feed is already configured. The default export label is **JesusOS updates**. Previously exported files stay where the user saved them.

## What the patches do

- **SystemUI:** six exact palettes (Rosé Pine, Catppuccin, Tokyo Night, Gruvbox, Nord, Everforest),
  chosen in Wallpaper & style. Any other colour, or raised contrast, keeps stock Material You.
  Borders on tiles and pop-up notifications.
- **Status bar:** the unlocked phone and lock screen share framed modules for the time in lilac,
  a notification count, the connection icons and the battery as five squares. The lock screen
  counts only notifications Android allows there, including those beyond the first three lines.
  The battery turns pink at 15% and shows a bolt while charging. The shade keeps a plain bar.
- Lock screen PIN, pattern and password: framed tiles under a small cross, one square per digit, and
  a pattern that joins into one shape. A wrong try is pink and says so in words. During a lockout the
  cross takes the keypad's place, empties and fills from the bottom. Android still checks the
  credential, sets the wait and offers the emergency call; the cross only shows it.
- Lock screen: a plain background with the cross, "jesus os" and up to three notifications as plain
  lines, with the time in the bar. A wallpaper chosen for the lock screen doesn't show. Android still
  decides which notifications appear and what they may show. While charging the cross is the battery
  level. Music adds one line with controls and moving squares. Emergency is Android's own button. The
  always-on display keeps Android's clock. There are no corner shortcuts unless you pick some in
  Settings. They stand above Emergency and the unlock hint.
- **Shade:** live tiles two cells wide, icon tiles, gaps, and two upright sliders of ten squares for
  brightness and media volume, the same in both stages of the shade. **Edit** moves everything by
  dragging, takes tiles out and changes the length of the sliders; TalkBack has an action for each.
  Android still keeps the list of tiles, and only their places are saved here, for each user. Music is
  one line under the tiles, the same as on the lock screen, in place of Android's player.
- **Notifications in the shade:** one frame with its title set into the border and a line between two
  notifications. Clear all is plain text below it, next to Android's history and settings buttons.
- **Power menu:** a framed list at the bottom of the screen. Power off and restart need a second tap.
  Lockdown, lock and emergency work as in Android.
- **Volume pop-up:** the upright squares of the shade in a small frame beside the buttons. Tapping the
  icon opens Android's volume settings, which also have the ringer.
- **Share list:** a framed list at the bottom, one app per row with the first one filled, and a search line
  for people and apps at the end.
- **New notifications:** a small window in the top right corner with the app's name in its border. Calls,
  alarms and notifications with their own view keep Android's pop-up and its buttons.
- **Low battery:** a small pink window in the same corner at 15% and at 5%. Tapping it turns on
  Battery Saver, and it goes away by itself.
- **Screenshot:** a framed bar at the bottom with the picture and Share, Edit, Ask and Delete. Ask
  hands the picture to quick-chat, which shows it before anything is sent. Capture more gets its own
  row where Android offers it. The bar goes away by itself.
- **Text menu:** one row with Cut, Copy, Paste and Rewrite. Everything else that Android or an app
  offers is behind the button at its end. Menus without Cut, Copy or Paste keep Android's order.
- **Permission requests:** a framed list at the bottom, every choice in the same plain row. This is an
  overlay with styles only (`vendor/permission`); Android still asks, enforces and blocks covered taps.
- **Settings main screen:** four framed groups with the current value at the end of each row. Modes
  moved to the Notifications page. About phone, Accessibility, Accounts and Safety & emergency moved
  to the System page.
- **Other Settings pages:** the same frames, with switches drawn as text squares. The Internet page has
  Wi-Fi, mobile data and the most used network settings.
- **Launcher3:** one bar at the bottom with search and the main apps, squares for the home screens,
  themed icons by default, each in a thin frame. T3 Code and Ardia show their own logos. An app
  without a single-colour symbol keeps its picture inside the frame. Covers the 4 by 5 and 5 by 5
  grids. Tells the live widgets when they are visible. There is no apps page: search, or a swipe up, opens a framed list over the home screen.
  It starts with the five apps opened most from the launcher, then has all apps from A to Z. Enter
  opens the filled row. Typing also finds app actions, pages of Settings and contacts, up to three
  of each. Contacts need a permission that the launcher asks for once, at the first search. The dock
  keeps the places it had, and the search bar gets the room that is left. Landscape keeps the plain
  list and dock. When SystemUI asks for more room above the navigation bar, for the line of
  minimized chats, the dock, squares and search move up and the home screens get shorter.
- **Home layout:** an overlay with the summary widget above the system monitor on the first screen,
  and apps, Agents among them, on the second. Used when the launcher first creates its database.
  `vendor/jesus` is inherited before `vendor/extra`, so it takes priority over the plain layout in
  [home](home/README.md).
- **ThemePicker:** the six presets. **Settings:** a squarer search bar in the theme's colours and [WireGuard controls in VPN](../networking/wireguard/Settings/README.md).
- **DeskClock:** alarms as framed rows under a picture of a clock, whose hands always show three o'clock.
  Tapping an alarm opens a page to change it, and an alarm can get louder slowly on its own. **World
  clock** is in the menu. A ringing alarm and a finished timer have two large buttons that work with one
  tap. A single timer stands under an hourglass, several stand in frames. The stopwatch shows its time
  in square digits above the laps. Clock is always dark and follows the chosen palette.
- **ExactCalculator:** a running log above a 4 by 5 keypad. Finished calculations stay above the
  prompt, and tapping an earlier result puts its exact value into the current calculation. **f(x)**
  shows the scientific keys and the overflow menu clears the log. Colours are system roles, so it
  follows the chosen palette and light mode. The package, view IDs and math are the originals.
- **Twelve (Music):** the player shows a cassette whose reels turn while music plays, in place of
  the cover. Below it are the song, a seek bar of squares, shuffle, repeat and queue, and large
  previous, pause and next tiles. Speed, song details, equalizer, visualizer, favourite and lyrics
  are still there. The library, queue and mini player keep their layout and use JetBrains Mono. The
  home screen widget is not changed.
- **DocumentsUI:** Files opens on **places**: Photos, Videos, Music, Downloads, Documents and
  Recordings, with their size and ten squares for their share of the used storage. The sizes are
  sums from MediaStore, read in the background. Like the lists they open, they include an SD card,
  except Recordings, which is a folder on the phone's own storage. They overlap, because a PDF in
  Download is both a download and a document, so they don't add up. A size that can't be read shows
  `—`. Below are **Recents**, the files from Android's own Recents, which go by the last change, and
  a search line. Folders use the same framed list, and the grid is still there. This is for the
  Material 3 layout that the ROM turns on. The picker that other apps open stays stock.
- **Fonts:** JetBrains Mono for every system text role. Apps that ask for `sans-serif` keep it.
- **Keyboard (LatinIME):** a JesusOS theme in the system colours and JetBrains Mono, with an accent
  coloured Enter. See [Keyboard](#keyboard).

## Home screen widgets

Touch and hold the home screen → **Widgets** and search for **System info** or **System monitor**. In the list they are under **JesusOS**, or still under the old name **System summary** on a phone upgraded from an earlier build, because the launcher keeps the name it cached. All three belong to `vendor/fetch` and use the colours of the current palette. They can be resized and show fewer rows or shorter texts when there is less room.

| Widget            | Shows                                                                                                 | Tap opens                                                    |
| ----------------- | ----------------------------------------------------------------------------------------------------- | ------------------------------------------------------------ |
| Date and summary  | The cross, OS, uptime, memory, free storage and date. Part of the default home screen.                | About phone                                                  |
| System info       | Device, OS, build, kernel, uptime, CPU, battery, storage and memory, laid out like fastfetch          | About phone                                                  |
| System monitor    | CPU use per core with its recent past, load, memory, swap, storage and network speed, laid out like btop | Battery use. The memory box opens storage, the net box data use |

**When they update.** The launcher holds one binding to the `Live` service for each kind while a widget of that kind is on screen. It lets go when the last one leaves: on another page, behind another app or with the screen off. Android doesn't count a page that is scrolled away as hidden, so the launcher checks the position whenever it draws. While bound, the monitor reads every 2 seconds (10 with Battery Saver) and the other two every 30. Nothing runs otherwise. One visible monitor keeps all monitors current. None of the widgets uses Android's periodic update, because that wakes a sleeping phone. The date and the uptime count in the launcher. A graph has a gap where no monitor was on screen, however short. Another launcher doesn't bind, so there the values stay as they were when the widget was added, resized or the phone started. The monitor therefore shows the time of its reading.

**Where the numbers come from.** `/proc/stat` and `/proc/loadavg` for the CPU, `/proc/meminfo` for memory, `StatFs` for the data partition and `TrafficStats` for all network interfaces together, so VPN traffic can count twice. What a phone or build doesn't provide says `n/a`. Only the picture in the widget picker uses made-up CPU and network values.

**CPU access.** Android doesn't let apps read `/proc/stat`. `vendor/sepolicy` gives this one app its own SELinux domain that can read it and `/proc/loadavg`. The domain has no network access. The app is signed with the platform key so that the policy can recognise it. It requests no privileged permission. On an image without the policy the CPU shows `n/a`.

## Keyboard

The built-in keyboard gets a new default theme, **JesusOS**. The other themes stay in the keyboard's settings, and a theme the user picked is kept. Other installed keyboards are not touched.

- The bottom row is `?123`, comma, globe, space, period and Enter. Enter keeps its real action, such as Send or Search. The emoji key, if the user turned it on, sits between the globe and space.
- The globe switches between the languages of this keyboard. Touch and hold it, or space, to choose another keyboard. With only one language the globe goes to the next keyboard, as before.
- Space shows the language. Sliding on space moves the cursor and never changes the language.
- On a phone, the Ukrainian rows are `йцукенгшщзхї`, `фівапролджє` and `ячсмитьбю`. Touch and hold `г` for `ґ`. Tablets keep `ї` under `і`.

**English and Ukrainian.** After the setup wizard and the first unlock, the keyboard adds Ukrainian once if the system language is English and the user hasn't chosen keyboard languages. From then on the keyboard's languages no longer follow the system languages. They can be changed in its settings.

**Language per chat.** A chat starts in the language last chosen there. Everything else, and a new chat, starts in the language last chosen outside chats. This needs an app that tells the keyboard which chat is open. Other apps switch by hand, as before. The keyboard never reads text or names to find out.

An app identifies the chat in `onCreateInputConnection`, or once per text field:

```java
textView.getInputExtras(true)
        .putString("org.jesusos.inputmethod.extra.CONVERSATION_ID", id);
inputMethodManager.restartInput(textView); // only if the chat changes in a focused field
```

- `id` is stable for the chat, unique within the app and at most 128 characters. Longer ones are ignored.
- It is opaque: a random value stored with the chat. Never a name, a phone number, or a database id that a later chat could get.
- Leave it out if no chat is open yet, for example while choosing who to write to.

The keyboard stores a salted hash of the app and `id` with the language, for the last 500 chats, and only reads it after the first unlock. With `IME_FLAG_NO_PERSONALIZED_LEARNING` it stores nothing and remembers the language until the keyboard's process ends.

**Ukrainian suggestions.** LatinIME ships without a Ukrainian dictionary, so it only suggests words it has learned.

## Upgrading a phone that is already set up

Nothing is reset. What changes depends on what the user chose before:

| Part                                                                  | After the upgrade                                                                           |
| --------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| Font, borders, corners, bars, dock, page squares, app search          | New look                                                                                    |
| Keyboard                                                              | New look, and Ukrainian if only English was in use. A chosen theme or language list is kept |
| Wallpaper                                                             | New one if the user never set a wallpaper, otherwise theirs                                 |
| Colours                                                               | Rosé Pine with the built-in wallpaper. With their own wallpaper, colours still come from it |
| A preset colour, icon shape, icon theme or light mode the user picked | Kept                                                                                        |
| Home screen icons and widgets                                         | Kept. The new layout is only used on first boot                                             |

To opt in to the rest: **Wallpaper & style** → the Rosé Pine preset for colours, and touch and hold
the home screen → **Widgets** → **System summary** or **JesusOS**. The previous T3 shortcut opens Agents. Long-press it for Settings.

## Verification

On the JesusOS 24.0 x86_64 phone, cold boot a copy of a stopped profile with the previous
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
