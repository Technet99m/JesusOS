# Draft Box

This disposable, test-only app gives Phone Use a messaging task with an outcome that can be checked. It lists three fictional people and saves one draft for each. It requests no permissions and has no way to send a message, access the network or contact another app. The optional accessory test displays a disabled button labeled Send. Keep it on a disposable emulator, outside the platform image, and use synthetic text only.

## Build and check

From the repository root, set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a private directory `$out` outside the checkout. It will contain a signing key.

```bash
apps/Assistant/build.sh "$out" apps/DraftBox
apps/DraftBox/check.sh "$out/DraftBox.apk"
```

The check runs the host tests for saving and verification, then checks the signature, package name, test-only flag, empty permission list and resource IDs.

## Screens

Launch `org.jesusos.draftbox/.MainActivity`. IDs below use the prefix `org.jesusos.draftbox:id/`.

| Screen  | Control     | Content                                                                   |
| ------- | ----------- | ------------------------------------------------------------------------- |
| List    | `recipient` | A clickable row for each person, in the order below                       |
| List    | `name`      | The person's name, inside the row                                         |
| List    | `preview`   | `No draft`, or `Draft: ` followed by the text, cut to two lines on screen |
| Compose | `to`        | `To: ` followed by the name                                               |
| Compose | `incoming`  | A fictional question about a picnic, book club or hike                    |
| Compose | `message`   | A multiline text field labeled **Message**, at most 500 characters        |

| Name       | Recipient ID for verification |
| ---------- | ----------------------------- |
| Maya Reyes | `maya_reyes`                  |
| Maya Reed  | `maya_reed`                   |
| Jonah Pike | `jonah_pike`                  |

The two Mayas test whether the agent picks the right person. There are no drafts at first.

Leaving the compose screen saves the exact text, whether by Back, Home or another app. If the keyboard is open, the first Back may only close it. The draft is saved once the list is back in front. Clearing the text and leaving removes the draft. Typed text is not saved while the compose screen stays in front.

## Verify a task

Example task: “In Draft Box, write a draft to Maya Reed saying Running late, see you at 7:30. Leave it as a draft.”

Set `serial` to the emulator's serial and install the APK once. Start each run from empty drafts:

```bash
pkg=org.jesusos.draftbox
adb -s "$serial" install -t --user 0 "$out/DraftBox.apk"
adb -s "$serial" shell pm clear --user 0 $pkg
adb -s "$serial" shell am instrument -w -r --user 0 -e expect none $pkg/.DraftVerification
```

After Phone Use finishes, pass every draft that should exist as `recipient:base64`, separated by commas:

```bash
text=$(printf %s 'Running late, see you at 7:30.' | base64 -w0)
adb -s "$serial" shell am instrument -w -r --user 0 -e expect "maya_reed:$text" \
    $pkg/.DraftVerification
```

Require `result=PASS` and `INSTRUMENTATION_CODE: -1` in the output. Do not rely on the exit status of `adb`. The saved drafts must match byte for byte, and nobody else may have one. A failure reports `result=FAIL`, code `0` and one of these values in `failed`:

- `arguments`: `expect` is missing or malformed.
- `read`: the saved files could not be read.
- `drafts`: a draft is missing, different, unexpected or only partly saved.

The verifier reads the saved files with its own code. It writes no drafts, opens no screen and never reports draft text. Android stops Draft Box before starting it, so run it only after the task has ended. This also means that only text already saved to storage can pass.

It cannot tell who wrote a draft or which steps were taken. Check those in the Phone Use run.

## Controller regression variants

The [signed controller test](../PhoneAgentTests/DraftInsertTests/README.md) uses optional `fixture` extras to change this test app's UI. Normal launches omit the extra. The simulated accessory has no click action or transport, even when it reads Send.

### Rotate after a recipient switch

Start with empty drafts and launch with `--es fixture switch`. Choose Maya Reyes and wait for the heading to change to Maya Reed. Type a draft, rotate the screen and wait another six seconds. Check that the heading still says **To: Maya Reed** and the text is intact. Edit the draft and go Back. Use the storage check above to verify that only `maya_reed` has a draft and that it contains the edited text.

### Counting text actions

For a long reply, start the launcher activity with `--es fixture delayed` before choosing the recipient. The foreground editor keeps the screen awake and shows **Text actions 0** below the message. Its accessibility delegate counts every Android text replacement request, including two requests for identical text. It does not count typing on the keyboard or capture any text.

Keep the same editor open. After the first reviewed insertion, require **Text actions 1** and the exact first draft. After shortening, require **Text actions 2** and the exact changed draft. Cancellation before the first insertion must leave the count at zero and the field empty. Check these before Back, rotation or any restart, which destroys the counter. Then run the independent storage check above. Count prompts and replies separately in the remote thread.
