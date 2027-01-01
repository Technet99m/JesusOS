# JesusOS design kit

Android resources and a few small views for JesusOS apps, matching the themed system UI. No dependencies or permissions. Every file, style, colour and drawable starts with `jos_` or `Jos`, so it can sit beside existing resources.

Requires API 34 for the system colour roles.

## Use it

In the platform, add the `JesusDesign` library to `static_libs`. An app that is also built outside the platform can copy `res/` and use the styles alone. The square slider, framed group, cross and cassette need the library.

```sh
cp -r ui/design/res/. apps/JesusAssistant/res/
```

```xml
<Button style="@style/JosButton.Primary" android:text="@string/ask_confirm" />
```

Set the activity theme to `JosTheme`, or `JosTheme.Overlay` for the panel that floats over another app.

## Principles

1. **One accent, one primary action.** Everything else is a border or plain text.
2. **Borders, not shadows.** Each container has a 1dp outline. A focused field or button has a 2dp one.
3. **Mono everywhere.** All text uses the system font, JetBrains Mono.
4. **State in words.** Each state has its own icon and a sentence. Colour only repeats it.

## Tokens

| Colour                        | Role                                     | Replaces in the assistant |
| ----------------------------- | ---------------------------------------- | ------------------------- |
| `jos_surface`                 | Overlay and full-screen background       | `surface`                 |
| `jos_card`                    | Previews, consent rows, replies          |                           |
| `jos_field`                   | Editable fields                          | `field`                   |
| `jos_border`                  | Outline of every container               |                           |
| `jos_text`, `jos_text_muted`  | Primary text, then labels and notes      | `ink`, `secondary`        |
| `jos_accent`, `jos_on_accent` | Primary action, focus, links             | `accent`, `on_accent`     |
| `jos_info`, `jos_error`       | In progress, then failure or destructive |                           |

In the default dark palette the accent is lilac `#c4a7e7`, borders are purple `#6e5a8c` and errors are pink `#eb6f92`. Everything sits on `#191724`. `ui/tests/run.sh` checks these values.

The colours point at Android's system roles, so they follow the user's palette and light or dark mode.

Spacing is 4, 8, 12, 16 and 24dp (`jos_space_1` to `jos_space_6`). Corners are 16dp for overlays, 10dp for cards, fields and buttons and 6dp for chips. Touch targets are at least 48dp.

## Square controls

| Control      | Use                                              | Notes                                                                                                 |
| ------------ | ------------------------------------------------ | ----------------------------------------------------------------------------------------------------- |
| Checkbox     | `JosCheck` on a `CheckBox`                       | `[■]` or `[ ]`. At the end of a row use `JosCheck.Bare` with a content description.                   |
| Slider       | `JosSlider` on a `SeekBar`                       | Ten squares. Any value above zero fills at least one. Android still handles touch, keys and TalkBack. |
| Framed group | `org.jesusos.design.FramedGroup`, `app:josTitle` | The title sits in the border and is a heading. `app:josActive` makes the border bright for one group. |
| Cross        | `org.jesusos.design.CrossView`, `app:josFilled`  | Fills from the bottom. TalkBack skips it, so put the meaning in text beside it.                       |
| Cassette     | `org.jesusos.design.CassetteView`, `setPlaying`  | 25 by 15 squares. The reels turn only while playing and visible. TalkBack skips it.                   |

`SquaresDrawable` also draws other counts and upright bars, for example the battery. R8 does not see a class that only a drawable names, so an app that shrinks its code needs `-keep class org.jesusos.design.SquaresDrawable { <init>(); }`. Layout `controls.xml` shows all of them.

![Square controls and the same kit on an Ask screen](screenshots/controls.webp)

## Patterns

Each pattern has a working layout in [gallery/res/layout](gallery/res/layout).

| State               | Layout            | Main styles                                            |
| ------------------- | ----------------- | ------------------------------------------------------ |
| Assistant panel     | `overlay.xml`     | `JosOverlay`, `JosField`                               |
| Question and image  | `compose.xml`     | `JosChip.Source`, `JosPreview`, `JosField`, `JosCheck` |
| Consent review      | `review.xml`      | `JosPreview`, `JosCard` with To, Question and Source   |
| Queued or received  | `pending.xml`     | `JosChip.Pending`                                      |
| Answer, follow-up   | `reply.xml`       | `JosChip.Done`, `JosCard`, `JosText.Prose`             |
| Failed, unconfirmed | `error.xml`       | `JosChip.Error`, `JosCard.Error`                       |
| Testing mode notice | `testing.xml`     | `JosText`, `JosCard`                                   |
| Fast question       | `fast_ask.xml`    | `JosActiveBar`, `JosOverlay`                           |
| Fast answer         | `fast_answer.xml` | `JosActiveBar`, `JosOverlay`                           |

Cancelled and expired requests are not failures. Use a plain `JosCard` that says nothing was sent.

Keep the assistant's `FLAG_SECURE`, `filterTouchesWhenObscured`, content capture exclusions, view IDs and button order. The kit does not set any of them.

## Agent testing mode

For test images only. Normal mode keeps the review step. The copy is in `jos_testing_strings.xml`.

- **Notice.** Shown once at first boot. Both choices are visible without scrolling and neither is preselected. Leaving the screen counts as **Keep off**.
- **Indicator.** `JosActiveBar` stays visible the whole time access is on, including over other apps. The label and **Stop** always appear together.
- **Stop.** Takes effect at once, with no confirmation, then shows `jos_testing_stopped`. It does not promise to recall data already sent.
- **Fast question.** One **Send**. The line under the field names what is shared and who receives it.

The kit supplies the look and wording only. The app decides when access is on, so show the indicator from the real state and not from a separate flag.

## Check changes

The gallery is a test app with synthetic content. It never goes into the product image.

```sh
export ANDROID_HOME=/path/to/sdk   # platform 35, build-tools 35.0.0
apk=$(ui/tools/build-app.sh ui/design/gallery /path/to/private/output ui/design/res)
adb install "$apk"
adb shell am start -S -n org.jesusos.gallery/.GalleryActivity --es state review
```

Use the layout name as the `state`. Check light and dark, and 1.5× font size. These captures use the stock LineageOS palette and font.

![Dark theme](screenshots/dark.webp)

![Light theme](screenshots/light.webp)
