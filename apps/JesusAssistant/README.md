# JesusOS Assistant

Open **Agents** and ask. It is the real T3 conversation, full screen, and the agent decides by itself when a request needs the phone. There are no modes to pick and no separate form for phone tasks.

The launcher opens the signed native client when available. To use the built-in web client, touch and hold **Agents**, then choose **Settings → Advanced → Web client**. This also works if the native app fails to start. The web client handles **Linked machines** and **Insert quote**. The floating card keeps its own rich answer view.

A cover replaces the conversation only while it starts, if it can’t start (**Try again**), or when nobody is signed in (**Sign in**, **Not now**). If the service restarts, the app reconnects and returns to the same conversation. It accepts a new certificate only from the signed service on the phone.

Settings are in Android’s **Settings → Agents**, under **Settings** when you touch and hold the Agents icon, and behind **Additional settings in the app** in App info:

- **Account:** whether the phone is signed in. Opens sign-in.
- **Linked machines** opens T3’s environment list and pairing form.
- **Phone access:** a guided setup for the assistant role, screen access and [Phone Use](../PhoneAgent/README.md).
- **Connection:** tap to test the phone’s service, the sign-in server and the model server.
- **Saved drafts** and **Diagnostics:** the offline text panel, and a report while phone access is on.

## Quick Chats

Start a question from the phone shortcut or camera on **This phone**. A new conversation, including a rewrite or a quick Phone Use request, goes to **Agents → History** by default. Search by title or project. A title starts with the typed instruction and leaves out the attached draft and picture. **Open chat** and History lead back to the same conversation for replies and approvals.

**Promote to thread** removes the Quick Chat tag in place. It keeps the project, messages and running work. **Hide finished chats after 30 days** is off by default and affects only the History list. Search includes those chats even with the filter on. Nothing is archived or deleted.

Chats started in Agents, file shares, and work explicitly sent to a linked project remain ordinary threads. A follow-up keeps its original thread. Existing history is never classified by device or message content. The phone honors an explicitly disabled T3 tag filter. On older images without Quick Chat support, new questions appear as ordinary threads.

## Native client handoff

The launcher accepts conversation IDs only from one-use, in-process tickets. It sends the signed client just the environment and thread IDs. The Android provider at `org.jesusos.assistant.mobile` answers `session` over Binder. It checks the caller’s package, UID, signature and unlocked foreground owner before requesting a session and checks again before returning it. The native app must be a system app on a handset. Only the development emulator accepts a separately installed copy with the same signature. The gateway cookie and certificate pin stay out of intents and saved state.

The same signature permission protects the client’s callbacks to `MobileActivity`. The client shares Android’s caller identity for the callback. History uses the same Quick Chat list and promotion operation as the web client and opens without a WebView. Sign-in opens the device-code screen. The web callback opens the last web conversation or the specified environment and thread.

## Choose a model

Open **Settings → Agents → Models**. Choose a model for **Assistant overlay** or **Camera** on this phone or on the selected linked project. The list comes from that destination. For models that offer reasoning levels, choose an effort or keep the provider default. **Save** applies both choices together. **Back** discards edits. **Project default** keeps the existing T3 behavior. An unavailable choice stays visible until you change it, and you can return to the default even when the list is offline. A new pairing gets its own preferences. **Notification summaries** only saves a future choice and never reads notifications.

The live card uses the choice when starting a thread. Invoking the other shortcut with a different model or effort starts a separate conversation even during the ten-minute retention interval. **Reply** in a conversation keeps its model and reasoning effort, including after a restart or preference change. **Send again** repeats the original request. The full client, image lab and lock-screen requests keep their own behavior.

Update the phone service and assistant together. Older services do not advertise models. To verify, choose different models or different efforts on the same model for the two shortcuts, reopen Settings, and check both choices. Invoke each shortcut in turn, then reverse the order. Check the thread and model in T3 after each Send and after a Reply. No model change should affect another thread.

## Ask over any app

Hold Power, or press Meta+Space, in any app. A prompt opens over it. If screen access is on, the prompt shows the picture that goes along, and **✕** beside it leaves the picture out. Send, and the reply is written into a small card while the app stays usable behind it.

- **Read the whole answer:** tap the text, the arrows at the top or **Full answer**, or swipe the card up. This also works while you write a reply. What you wrote stays in the field.
- **Tables, code and files:** the whole conversation is T3's own page of that thread, from the client on this phone. It shows wide tables, code, diagrams, checklists, pictures and attached files as Agents does, also while the answer arrives. Tables scroll sideways. A web link opens in the browser. A finished answer opens at its start. Pulling down at the very top makes the card small again. If the run needs an approval, stopped or failed, a line below the page says so. Until the page has loaded, and if it can't, the card shows the same answer as plain text. The small card always uses plain text.
- **Make it smaller:** Back, a swipe down or a tap beside the card goes from the whole conversation to the small card. The next swipe or Back, or **–** at any time, minimizes it to a tab at the edge of the screen. Tap the tab to bring everything back, including an unsent reply. The tab moves with your finger. Swipe it into the edge to leave only the mark in the status bar.
- **Close it:** only **✕** ends the conversation on the card. It is not there during a run, and asks first if a reply isn't sent. The thread stays in Agents.
- A small card you haven't touched since it opened leaves Back and the keyboard to the app. So does one you turn away from by touching the app.
- **Reply** continues the same T3 thread. **Open chat** shows it in Agents. **Stop** ends the run and keeps what was written. If Stop is unconfirmed, **Check status** follows that exact run again without sending another message. If file access expired, pair it again under Settings → Agents before trying Stop again.
- If the agent needs an approval or has a question, the card says so and leads to the chat. It never answers for the user, and takes no new message until then. Agents must also be paired with a linked machine to answer there. Otherwise answer on that machine.
- **Use as draft** puts the reply in the empty field that had focus when you asked. It never sends the draft. **Replace draft** works only in that same conversation and field, while it still contains exactly what the card wrote. Use **Reply** or open the shortcut again over the field. A new shortcut checks the field again. The camera carries no draft access.
- **Rewrite message** attaches the focused draft instead of the screenshot. Select part of the text first to get **Rewrite selection**. Check the excerpt and destination, then ask for the change. For example, “Make this friendlier”. Tap **Remove** to leave the text out. Sending the request shares that text with the chosen thread.
- Read the answer and tap **Replace message** or **Replace selection**. Nothing is sent to the recipient. **Undo** restores the previous text if the editor is still unchanged. **Reply** can revise the same range again without attaching the original a second time.
- This requires Phone Use and a single focused plain text message of up to 2,000 UTF-16 units with an identifiable recipient. A changed selection, draft, conversation or expired handle prevents replacement. If the card cannot safely extract a single finished text block, use **Copy reply** and review the text yourself. After a restart, open the shortcut again to request a fresh rewrite.
- If another machine is linked, a line above the field says where a new conversation runs. It starts on **This phone**. A conversation never moves. If the linked project changes while the user writes, nothing is sent until they check the new one.
- **Send again** repeats the same command, which T3 runs only once. It is offered only while the original command is available and delivery is unknown. After a restart, **Check status** can look up the saved message or turn. Check the chat before retyping a question because that creates a new request. A refused question returns to the field with its picture, and **New chat** asks it in a new thread.

The card is an ordinary overlay window (`TYPE_APPLICATION_OVERLAY`), only as large as what it shows. The keyboard, status bar and notification shade stay above it. It leaves the screen while the phone is locked, while Agents is open, and while [Phone Use](../PhoneAgent/README.md) works, so the agent never sees or taps it. Only the mark in the status bar stays. The notification says that a reply is ready, never what it says.

### T3's page in the card

`LiveReplyPage` loads the unmodified client at `/<environment>/<thread>`. A linked machine's thread uses `/linked/<phone>/<environment>/<thread>`, which the phone's server fills over its own link. There is no second Markdown renderer and no change to the client.

`res/raw/live_page.js` runs in that page. It hides the client's title bar, message field and actions that need them, because the card has its own. It also limits the page to reading: only an allowlist of read and subscribe requests reaches the socket, and Android refuses every HTTP request other than GET and HEAD. A stray tap can therefore not approve, send or edit anything. Approvals and questions are shown without their buttons and are answered in Agents. The page isn't visible or touchable until the script has confirmed all of this.

The script checks this again every second. It also checks that the page is connected and holds the question the card follows, because after a restart of T3 the page keeps its old text without a word. If a check keeps failing, the plain text comes back and the page is started again.

The script relies on `data-` attributes and icon names in T3 0.1.18. If a new client no longer has them, the card stays with plain text. After updating the client, open a long answer in the full view to check this. Formulas follow **Render math** in T3's appearance settings, which is off by default. Downloads are not offered in the card.

The camera’s **Ask** button opens the same prompt over the camera, with the photo. When Android hides overlays, the gesture opens the same card in a separate dialog. It shows the screenshot of that app, which you can remove before sending, and never carries a selection or editor access. **Text only · Screen not shared** means the new question has no screenshot either. Leaving this dialog discards unsent text and returns to the app. Only **Open chat** takes you to the full client.

`LiveReply` owns the card and one `ReplyStream`. `LiveReplySteps` holds the rules for size, Back and swipes. `LiveReplyShield` takes the second half of a double tap, so that it doesn't press a key of the app behind. `LiveReplyState` decides what is shown and has no Android code. `ReplyService` keeps the process alive during a run. Only the environment, thread, turn and message IDs are saved, to return to the conversation after an update or restart, for up to six hours or until the card is dismissed. Questions, replies and pictures stay in memory.

The microphone appears only if the phone has a speech recognizer. The current image has none, so questions are typed.

Without permission to draw over apps, a text prompt uses the dialog. A verified screenshot still uses the separate picture question without that permission or while a test host is connected.

## Link an agent to a project

1. On the other machine, create a new pairing code in T3. In **Settings → Agents → Link an agent**, enter its HTTPS address and code. Android may request local network access. Review the scope and choose **Allow and link**.
2. Pick one project. Open the shortcut over an app and choose the machine before asking a question. A new conversation starts on **This phone** unless you select the other machine. Follow-ups stay in the chosen thread.
3. For a screenshot or document, enable **Pictures and files** with a second, fresh code from the same machine. The client session can read and operate threads across that server. The phone limits its use to your chosen project and the conversations it opens. A chat started with a file uses this client to continue and stop that chat.
4. In another app, use **Share → Ask agent** for text or one file. Review the preview and the destination, enter a request and tap **Send**. A file must have a temporary read grant and be a JPEG, PNG, PDF or plain text file of at most 256 KiB. Very large images and messages that exceed the encoded request limit are refused. A PDF preview shows its name and size only. The separate **Use in Agents** text option still prepares a quote.
5. To disconnect, use **Link an agent → Disconnect**. This stops new requests from this phone. It cannot recall a message or undo work on the other machine. Check **Settings → Connections** there and remove any remaining access, including **Phone attachments**.

A T3 agent link and a WebView sign-in are separate. To browse a remote thread in the full client, also pair that client below. The [transport notes](../../tools/local-agent/jesusd/replies.md) explain the limits, recovery and isolated tests.

## Connect another machine

1. Open **Settings → Agents → Linked machines**. Android 17 may ask for local network access. Allow it for nearby machines. Public HTTPS hosts work without it.
2. In **Environments**, choose **Add environment**. Enter a T3 host reachable from the phone and a fresh pairing code issued there, or paste its pairing URL. Use HTTPS with a certificate trusted by Android. A reverse proxy must support WebSocket upgrades and preserve the host and HTTPS scheme. A desktop loopback address points back to the phone.
3. Wait for **Connected**. Close Settings and open the sidebar. Select a thread by its machine and project, or choose a project for a new thread. Review the permission mode and destination before sending. **This phone** still runs locally.
4. To include selected text, choose **Use in Agents** from Android’s selection or Share menu. Check the preview, then tap **Use in T3 chat**. Open the intended thread, tap the message box and choose **Insert quote**. Check and edit the draft, then send. Leaving Agents before insertion discards the offer. The client may save the draft after insertion.
5. To attach a file, use the composer’s attachment menu and choose **Files**. Check the machine first. Selecting a file can upload it immediately, before the message is sent. Android grants read access to the chosen documents. The app requests no storage permission or persistent grant.

Pair each machine directly with this client. The **Link** control under **Linked environments** lets agents drive another server. That separate relationship does not sign the phone in. Never move desktop cookies or tokens to the phone. To remove access, revoke the phone’s session on the remote host.

T3 streams replies directly in the conversation. On restart, Agents reopens the last conversation by its local route. It never resends the last message. If sending was interrupted, check the thread before retrying.

## Questions about a picture

The screen question and the camera’s **Ask** button work the same way: the picture, one text field and **Send**. A line above the field says what is sent and to whom. Normally that is OpenAI, through the account on this phone. The picture is sent only after **Send**, as a JPEG of at most 1,024 pixels and 300 KB. A follow-up also sends the question and answer above it. The name of the app on the screen is not sent.

Closing the question ends a request to the account at once. The app says **Nothing was sent** only if it knows that. Pictures are kept in memory and dropped with the screen. If nobody is signed in, **Sign in** returns to the same picture and question.

On the test image, a host with adb shell access can answer instead:

```sh
content call --uri content://org.jesusos.assistant.ask --user 0 --method connect
content call --uri content://org.jesusos.assistant.ask --user 0 --method disconnect
```

- `connect` returns `connected`, or `refused` unless the phone is unlocked with its screen on. It lasts 10 minutes and can be repeated. Reading `status`, `mode` or `diagnostics` never changes where a picture goes.
- `disconnect` returns `disconnected` and drops a request the host hasn’t collected. Turning off phone access does the same.
- The question names the host before anything is sent. With phone access off, the host also needs a separate review. The camera uses the host only with phone access on.
- The destination is fixed when the picture opens, including for follow-ups. If it changes, nothing more can be sent from that screen, and a new picture doesn’t keep the draft or the earlier answer.

On the integrated phone image the app contacts a separate service over a local socket. The app requests network access for the [upstream web client](../../tools/local-agent/jesusd/web.md) and no boot permission. The WebView runs the bundled T3 Code release through a pinned local HTTPS gateway. There is no JavaScript bridge to Android, unrestricted file access or support for arbitrary launcher URLs. T3 Code uses a separate local project and does not import older panel drafts. The assistant shortcut opens a [text-only prompt](../../tools/emulator/README.md#check-the-reply-prompt) when screen capture is off. Launcher and assist intents cannot prefill a question or approve a tool. To send selected text from another app, use the [share and selection preview](#share-text).

- **This phone** keeps up to 32 independent local threads in the current Android user's private app data. Each holds an editable instruction, an optional read-only quote and up to 64 clock results. Backup is disabled. Deleting a thread removes it from the saved state.
- **Save offline** keeps the draft when there is no model. Retry rechecks the local request. Only the exact command `/time` can run locally. Sending to the lab requires a separate review.
- **Review** asks to read and save the device time for the selected thread. **Run once** requires a fresh approval within 30 seconds. Stop, editing the request, switching threads, losing window focus, leaving the activity or restoring interrupted work cancels the approval.

This implements the [local fallback](../../PLAN.md#this-phone). The image ships without accounts. The [private test device instructions](../../tools/local-agent/README.md#private-test-device) cover provider sign-in, on-demand camera frames and one Settings task after normal owner authentication. An optional emulator relay can reach a real T3 project through the authenticated host. The [test assistant](../Assistant/README.md) is a separate package with simulated providers.

## Linked emulator lab

On the unlocked userdebug phone, the [live T3 runner](../../tools/emulator/live-t3.md) handles one conversation. The assistant accepts only the lab’s two fixed text requests or its color test image. Each has a separate review, a 30-second deadline and a single confirmation. Leaving the review or covering it cancels approval. A lost receipt may mean the request ran. Check the lab before any further action.

**Image lab** opens the Android system photo picker through **Pick photo**. A regular photo can be previewed and removed locally. For gesture screenshots, enable the option and select the assistant again. Open **Review Android screen access** and choose whether to grant the system request. If you decline, you can still pick a photo or continue with text. Android supplies the foreground screenshot and app identity on an assistant gesture. The app keeps only an eligible crop from a single Browser activity, discards unrelated or unavailable screenshots and falls back to the text panel when capture is unavailable. Speech recognition is disabled.

The review enlarges the exact 150 × 60 pixel crop without color interpolation. The only accepted content is one white-bordered test panel with five solid bars in random order. For gesture screenshots, display rounding within eight levels of 0 or 255 is corrected before matching. The photo picker and the outgoing RGB check still require exact colors. JPEG compression or resampling may prevent a match. Clear **Include source** to omit the app or picker label. The host then identifies the source as unknown. **Remove image** drops the image and source. **Continue with text only** opens the regular panel. Image approvals and results live in the app process, with no restart recovery.

## Share text

Select a comment in a browser, tap **Share** and choose **Use in Agents**. In apps that show Android's text selection actions, you can also select text and choose **Use in Agents** from the selection menu. The preview shows the exact quote. If a link follows the text, clear **Include source link** to leave it out. **Create draft** opens a new thread with that quote above a blank instruction field. Write your own follow-up and choose **Save offline**. The quote and any notices about shortened text or changed links stay with the thread through edits, stops, retries and reboots. Delete the thread to remove it. **Discard**, leaving, locking or rotating the phone drops it. An open preview closes when its window loses focus, including when the notification shade opens. Existing threads and drafts stay as they are.

- `ShareActivity` accepts only `ACTION_SEND` and `ACTION_PROCESS_TEXT` with type `text/plain` on an unlocked phone. It reads only `EXTRA_TEXT` for a share and only `EXTRA_PROCESS_TEXT` for a selection, and never falls back to the other. Subjects, streams, `ClipData` and URIs are ignored and never opened. If a sender attaches a URI grant, Android ties it to the preview's lifetime.
- The system package declares `android:forceQueryable` so Android editors can discover it even when their apps do not declare a package query. This makes the installed package visible to all apps. It grants no access to drafts. The menu depends on the editor. Use **Share** if the editor does not offer selection actions.
- A selection never changes the source text. The calling app always gets `RESULT_CANCELED` without data, even after **Create draft**. The read-only flag is ignored.
- The offline panel never interprets the quote or its source as a request. In T3, the model sees the edited message, including the quote. Even when the quote says `/time`, the clock requires typing `/time` separately and approving it. Control, bidirectional and most invisible characters are removed, and repeated blank space is collapsed.
- The excerpt is limited to 2,000 UTF-16 units and 40 lines, with a visible notice when shortened. Input over 16,384 units, or a link without any text, is rejected.
- A link at the end becomes the source. Links keep only the `https` host, port and path. Links with credentials, other `scheme://` addresses, non-ASCII characters or more than 1,024 characters are removed. Dropping a query can change which page opens, so the preview says when links changed.
- **Include source link** appears only when a sanitized source is kept, and starts checked. Changing it updates the preview at once and pauses both confirmation buttons for half a second, to reduce accidental taps while the preview resizes. Only the quote on screen is handed over and saved. Links inside the excerpt and the notices about shortened text or changed links stay either way.
- The unconfirmed text is never written to storage. A confirmed quote passes to the panel in memory and expires after 10 seconds. If Android stops the app in between, share again.

Older saved drafts remain editable exactly as stored. The app never infers that a legacy draft came from another app based on its wording. The next save replaces the old preference snapshot. A v1-only build cannot read the new v2 format.

The quote limits and normalization rules are part of the v2 format. Changes to these rules or to Unicode classification need a compatibility check and may require a migration. If any entry fails validation, the panel refuses to load the snapshot and leaves it intact. It does not offer partial recovery.

The app can't verify that the text came from a browser or that the link matches it. Addresses without a scheme and secrets inside a link's path are not detected. Check the preview before confirming.

## Verify

Follow the [product staging instructions](../../tools/platform/product.md) after a successful baseline build. Select JesusOS Assistant as the default digital assistant to enable system invocation. The [emulator test](../PanelTests/README.md) checks the installed partition, temporarily assigns the role on an unconfigured device and tests persistence across a real reboot. The stock SDK control installs the panel into the disposable user profile instead.

Run the state, share and gateway tests on the host from this directory, with a private output location outside Git.

```sh
classes=$(mktemp -d)
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$classes" \
    src/org/jesusos/assistant/LocalThreads.java \
    src/org/jesusos/assistant/LabPixels.java \
    src/org/jesusos/assistant/SharedDraft.java \
    src/org/jesusos/assistant/{CameraAskSession,LockAskRequest,PhoneResult,ChatRoute,ThreadHandoff,MobileStart,GatewayPin,SendToAgentInput,LiveReplyText,LiveReplySource,LiveReplyState,LiveReplySteps,ScenarioModels,QuickChat,HandsetProduct}.java tests/*.java
java -cp "$classes" org.jesusos.assistant.QuickChatTest
java -cp "$classes" org.jesusos.assistant.HandsetProductTest
java -cp "$classes" org.jesusos.assistant.ChatRouteTest
java -cp "$classes" org.jesusos.assistant.ThreadHandoffTest
java -cp "$classes" org.jesusos.assistant.MobileStartTest
java -cp "$classes" org.jesusos.assistant.GatewayPinTest
java -cp "$classes" org.jesusos.assistant.LiveReplyTextTest
java -cp "$classes" org.jesusos.assistant.LiveReplySourceTest
java -cp "$classes" org.jesusos.assistant.LiveReplyStateTest
java -cp "$classes" org.jesusos.assistant.LiveReplyStepsTest
java -cp "$classes" org.jesusos.assistant.ScenarioModelsTest
java -cp "$classes" org.jesusos.assistant.EntryPointTest
java -cp "$classes" org.jesusos.assistant.LocalThreadsTest
java -cp "$classes" org.jesusos.assistant.SendToAgentInputTest
java -cp "$classes" org.jesusos.assistant.SharedDraftTest
java -cp "$classes" org.jesusos.assistant.LabPixelsTest
```

For the Android document picker tests, run `tests/files/check.sh "$ANDROID_JAR" "$ANDROID_ALL_JAR" "$PRIVATE_OUTPUT"` with the Android 37 SDK jar, Robolectric’s Android 13 android-all jar and a private directory outside Git.

To test the socket payload after building the assistant, run `tests/reply/check.sh "$APP_CLASSES_JAR" "$ANDROID_ALL_JAR" "$PRIVATE_OUTPUT"`. Use the `classes.jar` in the intermediate directory printed by [the SDK build](../Assistant/build.sh).

### Linked chat smoke test

Use an isolated T3 server, a throwaway project with a streaming test provider and a disposable phone. Keep codes, pairing URLs, tokens and request headers out of screenshots and logs.

1. Retain a local conversation, pair the server, then check both names in the sidebar.
2. Open an existing remote thread. Add a selection and a question. Confirm the server has no new message until Send, then check both pieces of text arrived together. Look for at least two different partial replies growing in place before completion.
3. Send one follow-up. Close the app process partway through the reply. Reopen Agents and verify the same conversation returns without pairing. Check the server has exactly two prompts and two finished replies.
4. Start a new supervised thread in the same remote project. Send a distinct selection there. Confirm it has one exchange and the retained local conversation is unchanged.
