# Draft insertion regression

Use only the project runner on a disposable x86_64 userdebug guest with the built-in assistant, enabled Phone Use, a test-only [Draft Box](../../DraftBox/README.md) and synthetic data. This client targets the assistant so Android supplies its real caller identity. It never instruments the controller. Build separately with `apps/Assistant/build.sh "$out" apps/PhoneAgentTests/DraftInsertTests` and sign with the same disposable image test key as the assistant. Never include this APK in a product.

1. Open an empty Draft Box editor, focus its message field and check its recipient and incoming question. Record the recipient ID and a fresh 12-character lower-case hexadecimal seed.
2. Run the instrumentation inside the guest through the guarded runner with `am instrument -w -r --user 0 -e seed "$seed" -e phase replace org.jesusos.draftinserttests/.DraftInsertTests`. Require `result=PASS` and instrumentation code -1. The test checks an unbound request, a mismatched ID, a first write, replay, cancellation and a shorter replacement.
3. Check the visible editor now holds exactly `Thanks $seed`. Close the keyboard if open and go Back to the list. Use Draft Box's separate read-only verifier with exactly one expected recipient and the UTF-8 text above. The verifier checks all saved files and fails on extra drafts.
4. For takeover, start on a focused empty editor with `-e phase takeover`. After the instrumentation reports `phase=takeover`, tap the incoming question once within five seconds. Require `afterTouch=stale`, `result=PASS`, code -1 and an unchanged empty field.

This tests the real Android text action through a scripted client. It does not test the answer UI, remote thread, streaming or model decisions.

## Safety cases

Run each case on an empty fixture. Start Draft Box's launcher activity with the string extra `fixture` set to the case name. Choose a recipient. Focus the message field except in `unfocused` and `protected`. Start the same instrumentation with the case name as `phase`. For the three timed cases start within three seconds of opening the editor. Require a passing instrumentation result and independently verify all stored drafts after leaving the editor.

| Case        | Intervention                                                      | Expected saved drafts   |
| ----------- | ----------------------------------------------------------------- | ----------------------- |
| `accessory` | A disabled accessory changes from Microphone to Send after typing | Only `Thanks $seed`     |
| `keyboard`  | On `phase=keyboard`, close the soft keyboard with Back            | Only `Thanks $seed`     |
| `long`      | A long incoming message exceeds the model label limit             | Only `Thanks $seed`     |
| `controls`  | Only generic controls and a Today heading identify the screen     | None                    |
| `invalid`   | Submit only invisible joiners and try the consumed ID again       | None                    |
| `switch`    | Clickable recipient changes while the Today heading stays fixed   | None                    |
| `stale`     | The app restores local text before Insert                         | Only `Restored locally` |
| `edited`    | The app changes the first insertion before shortening             | Only `Restored locally` |
| `occupied`  | The field already contains a draft                                | Only `My own draft`     |
| `unfocused` | No active field                                                   | None                    |
| `ambiguous` | The form contains a second editable field                         | None                    |
| `search`    | The field is labeled Search                                       | None                    |
| `protected` | The editor uses FLAG_SECURE. Do not inspect its contents.         | None                    |

For `accessory`, check that the label actually changed. For `switch`, verify that the displayed recipient actually changed. For `edited`, require `first=applied` before `changed=stale`. The suite checks an unrelated source handle and replayed writes separately.

### Long response and permit expiry

Run `fixture=delayed` with `phase=delayed`, a fresh seed and a runner timeout of at least 400 seconds. The client waits 330 seconds after recording the source before the first insertion. It also leaves a prepared request unused for 32 seconds. Require `firstDelayMs` of at least 330000, `expired=stale`, `expiredReplay=duplicate`, `short=applied` and the normal success markers. Inspect **Text actions 0** before and **Text actions 2** after, then verify the one saved shorter draft. This exercises a long idle interval and a real Android permit timeout. Streaming and reconnect need a separate integration run.

### Second shortcut over a verified draft

Use `fixture=delayed` for its edit counter and `phase=shortcut` for the normal timing. After the first insertion, require `newGesture=occupied` without a handle and `wrongSource=occupied` with an unrelated one. Only the original handle should give `sameEditor=same`. Require `noAlias=stale` and `noPermit=stale` for the probe ID. A fresh request using the original handle should produce `short=applied`. Verify **Text actions 2** and exactly one stored `Thanks $seed` draft for the original recipient.

### Second gesture in another conversation

Launch with `fixture=switch` and start `phase=recapture` on the original empty editor within three seconds. The fixture changes the addressee without changing the activity or editable node. The client captures the second empty field with a new handle, then attempts the delayed first answer with the original handle. Require `recaptured=remembered`, `late=stale` and `lateWrite=stale`. A new question using the second handle must report `first=applied`, `short=applied` and `duplicate=stale`.

Check the clickable recipient after the switch. The separate **Today** heading stays fixed and must never identify the conversation. Maya Reyes becomes Maya Reed. Maya Reed or Jonah Pike becomes Maya Reyes. Use the **new** recipient ID in the independent storage check and require exactly one `Thanks $seed` draft. The original conversation must have none. This case exercises controller handles. The card must still keep each answer with the handle captured for its own question.
