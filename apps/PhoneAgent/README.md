# Phone Use on a development phone

Phone Use lets a model operate supported apps through Android accessibility. The [Feedback Lab demo](../PhoneUse/README.md) remains a separate regression fixture.
The controller accepts the JesusOS x86_64 development emulator. On the OnePlus 8 Pro it requires a built-in, non-test controller and the `OnePlus` brand. The product and device must match either `lineage_instantnoodlep` and `instantnoodlep` respectively, or the upstream override `OnePlus8Pro` for both. Both require a userdebug build, an unlocked primary user and explicit Phone access. This does not enable release builds or relax the emulator-only lab connection.

Open **T3 Code** on the unlocked English userdebug phone. Sign in once with a test account. Ask questions and request actions in the same local T3 conversation. The model decides when it needs the phone. Use synthetic data only.

For tasks in apps, long-press **T3 Code**, open **Settings** → **Phone access** and review the warning. Turn it on and enable **Phone Use** in Android Accessibility settings. These permissions are independent of sign-in.

- Ask “Which apps can you use?” to list available apps without opening one or reading a screen. All supported apps are available by default. Exclude individual apps under **Phone access** → **Manage app access**.
- Ask “Open Clock” or [try adding a test contact](../ContactVerificationTests/README.md). Leave the local T3 conversation or the Quick Chat card in front. The model can switch between allowed apps, including Files, Browser and ordinary Settings pages, without another prompt. Other local threads can also request access while the chat is visible. The requesting conversation can retain app text and window images.
- Tap **Stop** to end a run. After a task finishes or stops in the selected app, **Back to chat** brings the open conversation forward. It cannot switch threads. If Android closed the client or the gateway changed, reopen the conversation from history.
- For isolated development tests only, launch `org.jesusos.phoneagent/.MainActivity` explicitly. Its **Start** button runs a separate session with the same on-device sign-in. No desktop relay is required.

The controller discovers up to 200 launcher apps. It excludes protected packages such as credential providers, installers and the launcher. The lab variant keeps its short fixture list. Android permission dialogs, unexpected windows and private fields stop automation. The floating accessibility button can stay on. Its area is masked. Move it if it covers a control you need. Handle any Android permission prompts yourself and check for partial changes before asking again. A model can compose, edit, attach, submit and send. The instructions distinguish a draft from a request to send, but the controller cannot infer intent from a tap. These actions can have real consequences. Keep the test phone isolated. Never use personal data or accounts in target apps.

## Restricted lock-screen and lab tasks

The exact request “Turn on dark theme” grants access to a single setting on the English development image. The model can launch top-level Settings, scroll a visible list, open the Display row and tap the Dark theme switch once if it is off. It receives a limited vocabulary of headings, controls and switch state. Summaries, window titles and images stay on the phone. The phone verifies the visible switch and the applied configuration before reporting success. A matching state needs no tap.

The built-in, same-signer assistant can call `content://org.jesusos.phoneagent.tasks` while the owner is unlocked and agent mode and the accessibility service are on. Pass a fresh lowercase UUID as the argument to `start` and a bundle with only the string `task`. Keep the assistant in front until the model launches Settings. Start a fresh restricted tool process only on `state=accepted`. A duplicate UUID cannot start again, including after process death. Call `status` or `cancel` with the UUID and no extras. The controller retains the last 256 outcomes and a private record of claimed UUIDs until app data is cleared. A lost task is marked failed on restart.

The launcher runs `/product/bin/jos/phone-mcp --android --task-stdin` for that turn and exposes only the three phone tools. The launcher supplies the task UUID independently of model arguments. Every observation and action is checked against that grant. A later task or a manual session returns `stale`. The private input pipe starts with the 36-byte grant, followed by MCP messages.

## Local chat sessions

- Tap **Stop**, touch the app or press a hardware key to take over. Turning off access or locking the phone also stops work. Stopping cannot undo completed actions.
- The controller checks the active window and available controls again before each action. Every decision has a fresh ID and a 60-second deadline. A run lasts up to five minutes or 96 decisions. Loss of focus during a decision, unexpected display configuration changes and protected windows can end the run.
- A wait observes the same window. It cannot switch apps. After three consecutive skipped actions (changed or covered targets), or five observations with unchanged controls and pixels, the controller returns `stuck` and hands control back to the user.
- The agent can open another app, follow supported app handoffs, use Back, scroll, tap, long press and swipe. Home ends the run. Window captures omit other windows and mask system bars and keyboards. Visual gestures require a stable window and controls, unchanged pixels around the entire gesture, and a clear path. A covered gesture returns `last=covered` without touching the screen. A result with `last=changed` means the previous action did not run. Review the new observation.
- Editable fields support replacement, selection by UTF-16 offsets, insertion and the keyboard action where Android exposes it. A single edit can supply up to 2,000 UTF-16 units. The resulting field can contain up to 20,000 units. The observation shares a 20,000-unit budget across editable fields and flags truncated text. Keep drafts unsent unless sending was requested. Only test delivery in an isolated inbox.
- The model reports completion from the observed screen. Android does not verify the meaning of this summary. Use independent checks for persistent results, such as the [contact test](../ContactVerificationTests/README.md).
- Ordinary Settings pages are identified by the system app. Unknown pages, Settings dialogs and credential or permission screens require the user. File pickers and crop controls depend on the installed apps and their permissions. Files dialogs such as Rename, New folder and Delete can hide their controls from services that are not accessibility tools. If a smaller Files window has no readable controls, the run ends with `dialog`. Finish or cancel it yourself. A full-size Files window without readable controls ends the run with `window`. This check covers only Files. Dialogs in other apps may behave differently. Requests for folder access also need manual handling.
- Launching an app can bring back a picker that was left open on top of it. The run continues in the picker with `last=resumed` only if an earlier launch showed that app in the same Android task, Phone Use then saw this picker's app in that task, and the app is still allowed and offers a picker. This can be from an earlier run and for another item, so the model is told to go back and verify the item unless it opened the picker in this run. The controller forgets these tasks when its service restarts.
- If another allowed app is in front after a launch and is not such a picker, the result depends on its Android task. A different task from before the launch ends the run with `handoff`. Finish or go back from the screen in front, then ask again. The same task or an unknown one ends it with `window`, because the app may have been slow or failed to open.

The separate manual controller and lock-screen path retain their narrower actions, limits and Android result checks. Only the dedicated theme path expects a night-mode configuration change.

## What waits for your OK

Phone Use asks only before security, privacy, account or app changes and before anything that can't be taken back. The policy is fixed. No setting, chat or model turns it off. [AskFirst](src/org/jesusos/phoneagent/AskFirst.java) holds the rules.

| Goes ahead                                                     | Waits for you, once per action                                 |
| -------------------------------------------------------------- | -------------------------------------------------------------- |
| Opening apps, reading, scrolling, searching                    | Sending, posting, replying to an invitation, calling           |
| Writing, changing and saving a draft                           | Buying, paying, ordering, subscribing                          |
| Display, sound, rotation, vibration, Battery Saver             | Deleting, resetting, discarding                                |
| Wi-Fi, Bluetooth and airplane mode, and networks already saved | Joining a new network, pairing a device                        |
| Calendar events without guests                                 | Saving or leaving an event with guests                         |
|                                                                | Overwriting, and what the app says can't be undone             |
|                                                                | Installing, updating, removing or force stopping apps          |
|                                                                | Permissions, privacy and security switches, signing in and out |
|                                                                | Other changes in Settings, and controls nobody can read        |

- The controller checks the screen right before it acts, and holds the run. The question names the app, the control and the text it found. Quick Chat shows it when its card is on the screen, otherwise a bar over the app does.
- **Allow**, **Send** or **Save** covers this one action. **Edit** replaces a message first, and **Skip** refuses. The same action a second time is a new question with a new ID.
- A button that confirms something, such as **Confirm purchase** or **Save**, is judged by its own words and by all that the screen says. That includes text too long for the question, and text the model never gets because an observation has only its first 300 characters. The controller reads that part once and keeps only its topics.
- A warning such as "This can't be undone" counts for buttons that commit something. **Cancel**, **Reply**, **Open**, **Search**, **Save draft** and entries of a page don't ask because of the text around them. Vague words such as "permanently" count only in a dialog with a way out.
- **Share with Anna** and the like ask, because they name a recipient. A bare **Share** only opens a menu, unless the next point applies.
- **OK** or **Confirm** under a title such as "Send message" asks, also without a question mark. **Next** and **Done** there ask once the screen says to whom. In a small dialog the same goes for a line such as "Send the keys to Anna". Quoted words such as "Send me the keys" don't count.
- While a message is written, **Reply**, **Comment**, **Share** and **Forward** count as sending it, anywhere on the screen. So do they on a page for posting a photo, also without a caption. **Cancel** and **Save draft** don't, also right next to it.
- A bare **Turn off** or **OK** is judged by what its dialog turns off, such as two-step verification or location sharing, also in words such as "Friends will see where you are". Its question, its heading and what it says will happen count, in the text and in the window's title. That a setting can be found under Privacy, or that privacy settings stay the same, doesn't.
- An arrow back at the top of a page doesn't make that page a dialog.
- **Edit** is there only if exactly one field says that it is the message. Otherwise the question shows all written fields, and none of them can be changed there.
- After an answer, the controller reads the screen again. If the app, the text or the control changed, nothing is tapped. After **Edit**, everything else in the window has to be the same too, such as its recipients and attachments. Otherwise it asks again. A locked phone, a stopped run, **Stop** in the chat that asks, a question nothing could show and no answer within its time all count as no.
- Text that is cut off can't be allowed here. Finish that step on the phone yourself.
- Android's own permission dialogs, lock screen and protected windows stay out of reach, also after an **Allow**.
- Only the built-in, same-signer assistant can read or answer a question. The local agent service, T3, a shell command and the model can't, whatever mode the chat is in.

[Device actions](#device-actions) follow the same policy without the screen: an agent asks with `device_request`, and the question comes up in the same place. Code in this app that acts without a Phone Use run asks through `Asks.approve`. It blocks a worker thread until the user answers, and returns null only after an **Allow** for exactly that question. The caller checks its target again before it acts.

### What it can't see

The rules know only what the accessibility tree says, and the words of ten languages (English, Ukrainian, Russian, German, French, Spanish, Portuguese, Italian, Polish and Dutch).

- In another language, a button that the rules can't read asks. So do buttons without a name and taps on a drawn surface, such as a game or a map. Expect more questions there.
- A readable label outside the word lists goes ahead if the screen has no warning either. So does a list entry of more than four words, because it can quote anything, and an app that hides its text or mislabels a control.
- Recipients shown as chips or only as a picture aren't named in the question. Check them on the screen.
- An app can send or save by itself, for example when a draft closes.

This is a check on Phone Use, not a sandbox for the app in front. Don't rely on it with accounts you can't afford to lose.

## Guest transport

In local T3 conversations, `--android --interactive` exposes read-only `phone_apps` and binds each `phone_start` run to a fresh turn-specific grant. The restricted server exposes `phone_status`, `phone_observe` and `phone_act`. For a queued request, observe once, choose an app and pass its package with the observation ID and `launch`. Each accepted action returns a fresh observation or a terminal state. A late or repeated ID cannot execute. Supported actions are defined in the server's [tool schema](../../tools/phone-agent/main.go). Treat all app text and images as data.

Phone Use checks for a chat in front before returning the app list and through the first app launch. It recognizes the Assistant’s focused T3 WebView or one visible `jesus_local_chat` view in the focused signed native client. It also recognizes the [Quick Chat](../QuickChat/README.md) card. The card is an overlay that often leaves the focus with the app under it, so it counts while it is visible and nothing but an app or the card itself has the focus. It has the `live_local_run` view only while it shows a run on this phone that is known to go on and that the user hasn’t stopped. The line of a minimized chat doesn’t count, nor does the dialog that replaces the card over screens that hide overlays. The card leaves the screen when the task begins. From then until the first launch, the app under it has to stay in front. If the card hid that app, the first app to get the focus counts as the one under it. Only the development emulator accepts a separately installed native client. This checks the chat window. Other local threads may still request access while that chat is visible. The native client cannot call the controller socket or be selected as a target app.

Both ends verify kernel socket credentials. On the native image, `--android` checks the owner app UID and the exact connected socket label `u:r:jesus_phone:s0`. The product staging helper assigns that domain to the controller package and development signer. The controller checks UID 5901 and the exact SELinux peer context `u:r:jesus_runtime:s0` on the connected socket. It also accepts a direct connection under the unique UID of the built-in, same-signer assistant. The runtime and model sign-in are separate from this controller.

The isolated Debian test launcher uses UID 5901 in the userdebug `u:r:su:s0` domain. Only a sideloaded controller on this test emulator accepts that combination. The launcher writes the verified Android UID as a decimal number in root-owned `/etc/jesusos-phone-uid` and omits the argument.

To run the action policy and cancellation tests with `check.sh`, set `ANDROID_JSON_JAR` to the platform checkout’s `prebuilts/misc/common/json/json-prebuilt.jar`. To test draft formatting with Android spans on the host, set `ANDROID_ALL_JAR` to `prebuilts/misc/common/robolectric/android-all/android-all-13-robolectric-9030017.jar`.

## System controls without Phone Use

The same app lets a local T3 chat read and change ordinary phone settings in the background. Phone access, the accessibility service and the screen in front do not matter. [PhoneAgentApp](src/org/jesusos/phoneagent/PhoneAgentApp.java) opens the separate abstract socket `org.jesusos.system.v1` when the owner first unlocks the phone.

Only the local agent runtime can use it: UID 5901 with the exact socket label `u:r:jesus_runtime:s0`. Unlike the Phone Use socket, it refuses the assistant. The `su` exception for a sideloaded controller on the test emulator still applies. Each connection carries one JSON line of up to 1 KiB and one reply.

```json
{"op":"get","setting":"brightness"}
{"op":"set","setting":"media_volume","value":7}
{"ok":true,"setting":"media_volume","value":7,"min":0,"max":30,"mode":"normal"}
{"ok":false,"error":"unverified"}
```

These changes ask nobody, so the list in [SystemEndpoint](src/org/jesusos/phoneagent/SystemEndpoint.java) is closed and holds only ordinary, reversible settings. Anything that affects security, privacy, accounts or apps needs an approved device action instead.

| Setting                                                                             | Value                                                                | Mode                                     |
| ----------------------------------------------------------------------------------- | -------------------------------------------------------------------- | ---------------------------------------- |
| `brightness`                                                                        | 1 to 255 on Android’s linear scale, not the percentage of the slider | `manual`, `adaptive`                     |
| `adaptive_brightness`                                                               | 0 or 1                                                               | `off`, `on`                              |
| `screen_timeout`                                                                    | 15 to 1800 seconds                                                   | `normal`, `custom`                       |
| `auto_rotate`                                                                       | 0 or 1. Turning it off locks the present rotation                    | `off`, `on`                              |
| `screen_rotation`                                                                   | 0 to 3 quarter turns. Only with auto-rotate off                      | `locked`, `automatic`                    |
| `media_volume`, `ring_volume`, `notification_volume`, `alarm_volume`, `call_volume` | Android’s steps. Zero mutes, where Android allows it                 | `normal`, `muted`, `fixed`               |
| `ringer_mode`                                                                       | 0 silent, 1 vibrate, 2 normal                                        | `silent`, `vibrate`, `normal`            |
| `wifi`, `bluetooth`                                                                 | 0 or 1                                                               | `off`, `turning_on`, `on`, `turning_off` |
| `battery_level`                                                                     | 0 to 100, read only                                                  | `charging`, `discharging`                |
| `battery_saver`                                                                     | 0 or 1, read only                                                    | `off`, `on`                              |

- `min` and `max` limit what can be set and never depend on the present value. Android can hold another value: a stream that it muted reads 0 with the mode `muted`, even if the lowest volume is 1, and a timeout set elsewhere reads as it is with the mode `custom`.
- Android shows Do Not Disturb as the ringer mode `silent`. Setting `vibrate` or `normal` turns Do Not Disturb off, and setting `silent` turns it on. Raising `ring_volume` from silent can turn it off too. The tools tell the agent to mention that.
- `value` is always read from Android after the change. It can differ from the request: the endpoint limits it to `min` and `max`, and Android can apply its own limit. Compare the two.
- A change of brightness never turns adaptive brightness off, so Android can move the value again. A panel can have a higher physical minimum than the stored value shows.
- `wifi` and `bluetooth` are switches only. Android reconnects to what the owner saved. There is no way to scan, pair, join a network or read a name or address. Android switches them in the background. The endpoint waits up to three seconds, then reports `turning_on` or `turning_off`. A radio that is turning on still has the value 0, and one that is turning off still has 1.
- A request whose connection was closed while it waited for others changes nothing. `phone-mcp` drops its waiting calls when the chat closes its input.
- Dark theme, airplane mode and the Battery Saver switch need permissions that Android gives only to privileged apps, so they are not offered.

| Error           | Meaning                                                                          |
| --------------- | -------------------------------------------------------------------------------- |
| `invalid`       | Unknown, missing or extra fields, or a value that is not an integer.             |
| `locked`        | Another user is in front. An ordinary lock screen does not block these controls. |
| `needs_consent` | The owner has not given the access below.                                        |
| `denied`        | **Modify system settings** is off for this app, or a device policy blocks it.    |
| `airplane`      | Android lets only its own settings switch Wi-Fi in airplane mode.                |
| `refused`       | Android did not accept the switch, for example in satellite mode.                |
| `automatic`     | Auto-rotate is on, so a locked rotation would have no effect.                    |
| `ringer`        | Vibrate or silent keeps the notification volume at zero.                         |
| `fixed`         | This device has no adjustable volume.                                            |
| `read_only`     | The setting can only be read.                                                    |
| `unsupported`   | The phone has no such hardware.                                                  |
| `cancelled`     | The caller closed the connection first.                                          |
| `unavailable`   | Android could not report the setting. Nothing was changed.                       |
| `unverified`    | The change was sent, but the setting did not move or could not be read back.     |

Android asks the owner for two kinds of access, and nothing in the image grants them in advance. The agent can open the page with the device action `consent.open`, but only the user can allow it there.

| Consent          | Needed for                                      | Where                                                     |
| ---------------- | ----------------------------------------------- | --------------------------------------------------------- |
| `bluetooth`      | Changing `bluetooth`. Reading works without it. | Android’s **Nearby devices** dialog, a runtime permission |
| `do_not_disturb` | Entering or leaving silent mode                 | **Do Not Disturb access** in Android Settings             |

[permissions.txt](permissions.txt) lists every permission of the app. Android grants `WRITE_SETTINGS` and lets an app switch Wi-Fi and Bluetooth only if it is in the system image. It does not have to be privileged. A sideloaded copy needs **Modify system settings**, and its radio switches answer `refused`.

The app is `persistent` because Android 17 silently ignores volume changes from a process without foreground audio control. Android keeps a persistent system app running and restarts it after a crash. This also applies to the accessibility service in the same process. A sideloaded copy is not kept running.

Android refuses to update an installed persistent app, so `adb install -r` fails with “Persistent apps are not updateable”. Use a fresh guest, or build the app into the image.

## Device actions

Chats start with Full Access, so T3 does not ask before a tool call. For actions on the phone, [ActionBroker](src/org/jesusos/phoneagent/ActionBroker.java) is the gate. It runs in this app, behind the abstract socket `org.jesusos.actions.v1` with the same peer checks as the system controls. `phone-mcp --android --actions` gives a chat these three tools, and `device_stage_apk` for [installed apps](#installed-apps):

| Tool             | What it does                                                                                                         |
| ---------------- | -------------------------------------------------------------------------------------------------------------------- |
| `device_actions` | Lists the actions, whether each asks the user, and the access that is still missing.                                 |
| `device_run`     | Runs an action that needs no question. Any other action is refused with `approval_required`.                         |
| `device_request` | Asks the user to approve one exact action on the card of the chat or the Phone Use bar. If they agree, runs it once. |

Only the names in [ActionPolicy](src/org/jesusos/phoneagent/ActionPolicy.java) run without a question: reading what the user has allowed, opening something in front, and changes that are easy to undo. Everything else asks. That covers security, privacy, accounts, apps, sending, buying and deleting. No setting, argument or earlier answer changes this.

For an action that asks:

1. The action checks its arguments and finds its target. It writes the question itself. Hidden characters are shown as `<U+202E>`. Text that is too long to show is refused.
2. The question is bound to a hash of the action, its arguments, the Android user, everything shown and every fact the action adds, such as a version or signer.
3. Only the signed assistant or this app’s own bar can answer. Neither the socket nor `phone-mcp` carries an approval, so the agent’s shell cannot give one.
4. After the answer the action looks up its target again. If anything in the hash differs, the phone is locked, the chat turn ended or the connection closed, nothing runs.
5. The action runs once. Asking for the same thing again needs a new answer.

A question ends after two minutes. It is refused while a Phone Use task runs, because that task could tap the answer. Requests, arguments and exceptions are never logged.

### Add an action

- Implement [DeviceAction](src/org/jesusos/phoneagent/DeviceAction.java) and add it in [DeviceActions](src/org/jesusos/phoneagent/DeviceActions.java). `plan` must change nothing, because it runs twice. Put everything that identifies the target in `bind`.
- It asks by default. Add its name to `ActionPolicy` only if it fits the rule above. It can still ask for some targets with `Plan.ask`. Use `Plan.show` if it opens a screen, so that it is refused while the phone is locked or its screen is off.
- Return missing access from `needs` and describe it in [Consents](src/org/jesusos/phoneagent/Consents.java). `consent.open` then shows the user its page. Only the user can turn it on there.
- List a new Android permission in [permissions.txt](permissions.txt) and the manifest, in the same order. Staging and the package check refuse any other.

Two actions come with the broker: `consent.open`, and `phone_use.set_app_access`, which changes **App access** for one app and always asks.

### What this does not cover

- Inside an app, Phone Use only sees the screen. [AskFirst](src/org/jesusos/phoneagent/AskFirst.java) recognizes consequential controls by their labels and place, which can miss one. Prefer an action over the screen where one exists.
- Approval needs a Codex chat turn that `phone-mcp` can follow. Other providers on the phone get a refusal from `device_request`.
- The `call` in a request only picks the chat that shows the question. A shell in the runtime can forge it, but not what the question says.
- An app’s confirmation is not proof of the result. For example, a message handed to an app may still fail to send.

## Installed apps

A local chat can list, open, install, update and remove apps through the device actions in [PackageActions](src/org/jesusos/phoneagent/PackageActions.java), without a Phone Use task.

| Action               | Asks the user | What it does                                                                                                                |
| -------------------- | ------------- | --------------------------------------------------------------------------------------------------------------------------- |
| `packages.list`      | No            | Lists apps with an icon.                                                                                                    |
| `packages.info`      | No            | Reads the version, signer and sensitive permissions of one app.                                                             |
| `packages.launch`    | No            | Opens an app that Phone Use may open.                                                                                       |
| `packages.settings`  | No            | Opens Android’s page of an app. Only the user can change permissions, force stop or disable an app or clear its data there. |
| `packages.stage`     | No            | Takes an APK with the tool `device_stage_apk`. Installs nothing.                                                            |
| `packages.install`   | Yes           | Installs or updates the app of a stage.                                                                                     |
| `packages.uninstall` | Yes           | Removes an app and its data.                                                                                                |
| `packages.status`    | No            | Reads what became of an install or removal.                                                                                 |

- **The file:** `phone-mcp` opens one local APK of up to 512 MiB and streams it over the authenticated socket. Android’s side writes it into its own install session and checks the SHA-256. The agent cannot change it after that. A stage works once and ends after 30 minutes or a restart. Split APKs and bundles are not supported.
- **The approval:** The question shows the package, both versions, the file name, the SHA-256, the signer and Android’s own sensitive permissions, all read by Android. Permissions that other apps define are not listed. Only the file name comes from the agent. Any change of the target while the user decides ends the request. The bytes in the session are read back and compared before the commit.
- **Android’s own rules stay:** Phone Use has `REQUEST_INSTALL_PACKAGES` and `REQUEST_DELETE_PACKAGES`, like any app store without system rights. The user has to allow it once to install unknown apps, and Android confirms every install and removal on its own screen. No permission is granted on the way, and Android treats the app as sideloaded.
- **Refused before asking:** a different signer, an older version, the removal of a system app, apps excluded from Phone Use, and any change to Phone Use, the assistant or the native chat.
- **The outcome:** `installed`, `updated` and `removed` are only reported after the package manager shows exactly that version and signer, or no app. Right before Android’s screen opens, the installed app is compared with the approved one again. If it differs, nothing opens and the state is `changed`. If nobody answers Android’s screen for five minutes, the session is dropped and the state is `expired`. Android can’t withdraw its removal screen, so a late tap there still counts and the state then changes to `removed`.
- **Removal is by name:** Android’s removal screen only gets the package name and removes the version that is installed when the user confirms. An update that lands while it is open is removed too. Phone Use cannot prevent that without system rights, so the question says it and `removed` names no version. Android may also offer to keep the data.

Apps without an icon are hidden from Phone Use, because it does not ask for `QUERY_ALL_PACKAGES`. If such an app is already installed, the question says only that Phone Use cannot see it. Android’s screen then shows that it is an update.

Android can drop a screen that is opened from the background without an error. Phone Use therefore opens its own empty window first and continues only once that is in front. Otherwise the state is `unavailable` and nothing is installed. Only one install or removal can wait for the user at a time. Opening an app or its settings still works meanwhile.

## Notifications

An agent can read notifications when the user asks about them, and answer one after the user approves it on the phone. Turn on **Phone Use** under Android's **Notification access** first. It is off by default, and neither the image nor an agent can turn it on. Ongoing notifications, such as music, are not included unless you add that type on the same page.

| Action                  | Asks   | What it does                                                                                             |
| ----------------------- | ------ | -------------------------------------------------------------------------------------------------------- |
| `notifications.list`    | no     | Lists what is showing now.                                                                               |
| `notifications.history` | no     | Reads what arrived since access was given, for a summary. It can wait up to 8 seconds for something new. |
| `notifications.reply`   | always | Fills in the reply field of one notification. The user sees the recipient and the complete text first.   |

- The [listener](src/org/jesusos/phoneagent/NotificationAccess.java) never sends anything by itself. A notification leaves the app only as the result of a call, and then goes to the model of that chat.
- The history is in memory only: up to 200 entries, 10 versions of one notification and 24 hours. A new reply button, or another change that leaves the content the same, does not keep an entry longer. Turning off access, a restart of the app and Android's lockdown mode erase it. Blocking an app's notifications, clearing its data or excluding it under **Manage app access** erases that app's entries.
- The phone must be unlocked. Work profiles, private spaces, the Assistant and T3 Code are left out. Android hides the sign-in codes it recognizes. English code messages and notifications that an app marks as secret also come without their text. That check looks at all messages of a notification together, because a code is often sent on its own. It can hide harmless text, such as “I’ll pass on dinner” followed by “Lands at 1830”.
- A reply ID belongs to one version of a notification. If its text, recipient or reply button changes before the reply is sent, nothing is sent and the result is `stale`. That includes another person or chat with the same name, if the app gives them their own keys. Those keys stay on the phone. Each version can be answered once.
- A reply needs a button that the app marks as one, made by the app that posted the notification, and a complete recipient name that can be seen. Invisible characters alone are no name. A group chat is shown as one, and can only be answered if the app names the group. Without a chat name, exactly one named person other than the owner must have written. People with the same name but different keys or addresses count as different people. For older apps without that mark it must be the only text field of a chat notification. The button must have a visible name of at most 40 characters. The question shows the name of the button, shortened if needed, and a change in any part of it also makes the reply `stale`. The result `handed_over` means the app received the text. Android does not say whether it was delivered.
- A notification cannot be answered while a button of any other notification leads to the same place, because the reply could reach the wrong chat. That counts everything Android shows, also excluded apps and other profiles, but only compares where the buttons lead. The result is `ambiguous`.
- An app can change where its own reply button leads without changing the notification. Android's notification shade has the same limit.

## Product staging

In the private product staging run, call [build-mcp.sh](../../tools/phone-agent/build-mcp.sh) with the helper output directory and include `phone-mcp` in the runtime binaries. After staging the runtime policy, call [stage.sh](../../tools/phone-agent/stage.sh) with the fresh staging tree. This adds the controller, native library and socket policy for the userdebug target. Installing the app does not turn on its accessibility service.

## Build and validate

Use the SDK and a private absolute output directory outside the repository as described in the [fixture build instructions](../FixtureTests/README.md). Set `ANDROID_NDK_HOME` to the Linux NDK or point `PHONE_CLANG` and `PHONE_SYSROOT` at an existing Android toolchain and its NDK sysroot. Build the controller with its native peer check and the optional lab variant separately. Sign both controller APKs with the development image's assistant signing key in the trusted build environment. The fixture builder's temporary signature alone cannot pass the assistant mode check.

```bash
apps/PhoneAgent/build.sh "$out"
for app in PhonePractice PhoneAgentTests DebugSettingsTests JellySelectionTests; do
    apps/Assistant/build.sh "$out" "apps/$app"
done
apps/PhoneAgent/lab/build.sh "$out"
# After signing the two controller APKs
apps/PhoneAgent/check.sh "$out/PhoneAgent.apk" "$out/PhoneAgentLab.apk"
apps/PhonePractice/check.sh "$out/PhonePractice.apk" "$out/PhoneAgentTests.apk"
(
    cd tools/phone-agent
    go test ./...
    go vet ./...
    export CGO_ENABLED=0 GOOS=linux GOARCH=amd64
    go build -trimpath -buildvcs=false -o "$out/phone-mcp" .
    go build -trimpath -buildvcs=false -o "$out/phone-probe" ./probe
    go build -trimpath -buildvcs=false -o "$out/static-check" ./probe/stage
)
```

Use the [isolated emulator runner](../../tools/emulator/README.md) with the custom image and its checksum file. Choose a free port and one mode for a fresh guest.

```bash
bun tools/emulator/smoke.ts --kind lineage --checksums "$checksums" --out "$evidence" \
    --port "$port" --provision --boots 1 --jelly-selection "$out" --phone-agent "$mode"
```

| Mode         | What runs                                                                                                                                                                                                                                                      |
| ------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `semantic`   | A restricted subscription-backed model chooses each action on a fresh randomized list. Android independently verifies the destination and note.                                                                                                                |
| `visual`     | The same task with labels drawn only as pixels. The test requires an actual coordinate tap.                                                                                                                                                                    |
| `calculator` | The restricted model multiplies a fresh pair of numbers in Android Calculator. The test reads the result field for two seconds.                                                                                                                                |
| `theme`      | A restricted model navigates Settings, changes the theme and verifies an already-on request. Independent checks cover unauthorized access, Stop, takeover, locking and restoration. Only the test APK allows the inverse through the UI for setup and cleanup. |
| `offline`    | A deterministic guest MCP client tests the installed controller, observation IDs, Stop, takeover, rotation, a protected window and a dialog without model credentials.                                                                                         |
| `parcel`     | A guest MCP client taps Track in two builds. An independent Android driver checks the installed APK digest and stable visible status. Supply the [Parcel fixtures](../PhoneAgentTests/README.md) as `failing.apk` and `fixed.apk`.                             |

Only the first four modes use the lab APK. Its shell-only provider transports observations and replies to the restricted host model adapter. It is absent from the product APK. The model cannot call host tools or issue shell commands. The two offline modes use the product APK. The harness temporarily enables rooted debugging on the verified disposable guest for staging and restores it afterward. All task actions run through the same Android service.

### Offline ARM64 package check

With a Linux Android NDK, use a separate private output directory and run the two commands below. The checker uses `unzip` and GNU `readelf` to check the packaged library’s actual machine type and the SDK to verify APK alignment and signing. The default architecture is x86_64. The lab and emulator tests stay on x86_64.

```bash
JESUSOS_ARCH=arm64 apps/PhoneAgent/build.sh "$arm_out"
JESUSOS_ARCH=arm64 apps/PhoneAgent/check.sh "$arm_out/PhoneAgent.apk"
```

This checks the SDK artifact only. The OnePlus gate still requires the built-in controller from the development system image. A temporary signing key cannot enable Phone Use on a handset.

## Inserting an answer from the card

The signed assistant can request one edit after a tap on the card. Phone Use waits for the card to leave, shows Stop and checks the editor again. It never clicks a button, presses Enter, uses the clipboard or sends the message.

- Before the prompt covers the app, `inspectDraft` checks the unlocked foreground window and a single focused message field. It refuses protected screens, passwords, search boxes, subject fields and ambiguous forms. An empty field gets a new handle. The older `rememberDraft` operation still returns only a status. For a previous insertion, supplying its handle as `source` can return `same` without renewing access.
- For a nonempty plain text field up to 2,000 UTF-16 units, `inspectDraft` can return `rewrite` with a selection flag and just the selected text, or the whole draft for a collapsed caret. The assistant only includes this text in a request after the user chooses Rewrite. The screenshot is removed. The controller retains the range, its text and a fingerprint of the whole editor locally in memory. Handles expire after 15 minutes, on process death or on lock.
- `prepareDraft` takes a new UUID, the source handle and the foreground package. The original app, window, unambiguous recipient and field must match. A screen with only generic controls cannot identify a conversation. Keyboard insets, a counter or a changing accessory button do not identify it either. It binds the current window, screen revision and field for up to 30 seconds. Reusing a claimed ID fails, including after restart.
- `applyDraft` takes that ID and the displayed text. A fresh Android window capture must succeed and the original field and revision must still match. For a rewrite the complete original text, selection and recipient must still match. The controller splices the new text into the original range locally. Phone Use issues at most one accessibility text replacement, then reads the field again. Only exact readback produces `applied` and updates the fingerprint for the next turn. An `unverified` result may have changed the field. Check the app before trying again.
- `undoDraft` takes a fresh prepared ID and no text. It restores only the prior verified range if the editor still matches. Successful Undo retires the handle.
- `cancelDraft`, touch, a key press, display changes, locking or revoking access prevent pending edits. A completed edit is not undone.
- The existing app exclusions, locked and protected window checks apply. The provider accepts calls only from the signed, built-in assistant. Only `inspectDraft` can return an excerpt. The provider never returns the window image. The general chat task still requires the assistant in front.

For regular Phone Use tasks, the assistant can observe `content://org.jesusos.phoneagent.tasks/active` and call `overview` after a change. Once the result is visible in the card, `shown` with that exact result ID dismisses the finished bar. It cannot dismiss an active task. `call` names the tool call that started the current or last task, as a SHA-256 digest of its Codex turn ID and call ID. It is empty for other tasks. The assistant ends only the chat that made this call, and no chat if it finds none. A waiting question carries the same `call`, or none if it is about a phone setting without a task.

See [the isolated insertion test](../PhoneAgentTests/DraftInsertTests/README.md) for a controller-only check.
