# Select comments in Jelly and keep one draft

This test-only APK instruments its own process on an English API 37 Lineage
phone emulator. It needs the system copies of Jelly and JesusAssistant, a fresh
unlocked user 0 without a lock credential, and no other tests on the same boot.
It declares no permissions. Its only exported activity displays a synthetic parcel. Keep it out of the image.

Build with SDK platform 35 and build-tools 35.0.0. Set `ANDROID_PRODUCT_OUT` to
the integrated emulator product and `run` to its build receipt directory.
From the manifest checkout, run

```sh
out=$(mktemp -d ../jelly-selection.XXXXXXXX)
apps/JellySelectionTests/build.sh "$out"
bun tools/emulator/smoke.ts --kind lineage --provision --boots 1 \
  --checksums "$run/images.sha256" --jelly-selection "$out" --out "$out/evidence"
```

The runner serves a static local page with two one-word comments and a fresh
marker. The network probe and the browser use different paths. Only the browser
path serves the comments. There are no links, inputs, scripts or remote assets.

The driver waits for the marker and both comments in the visible WebView.
It long-presses **Riverstone** at the center of its current text bounds and
looks for **New local draft** in the selection toolbar or its overflow menu.
The assistant must show exactly that word as quoted text, without a changed
link or truncation warning. The driver chooses **Discard** and waits for Jelly
to return. It taps plain text to clear any old selection and repeats the
test with **Amberleaf**. Failure to locate the selection action fails the test.
The driver never substitutes a direct intent or the browser's page sharing menu.

After both discards, the driver selects **Riverstone** again and chooses
**Create draft**. The panel must open Thread 2 with only that read-only quote, a
blank instruction, no approval and no history. The driver enters
`Follow up on <12 hex>` with the unique suffix of the page marker and chooses
**Save offline**. The quote and instruction must stay paired with the offline
status. The runner skips panel screenshots and failure screenshots in this suite.

The host then reboots the emulator and runs the driver again with the same
marker. This phase opens the built-in panel with an explicit Assist intent. The
saved pair and offline status must return without history or an approval.
The thread menu must list only Threads 1 and 2. Thread 1 must be blank with no
quote. The driver then returns to Thread 2 and checks the pair again. It
never chooses **Retry**.

The test APK then checks the restored fields against the exact synthetic
comment and instruction for this run. It passes only this pair to the
[linked client](../Assistant/LINKED.md) in the test process. An in-memory
host accepts the launch and drops its reply. The client reloads the request
from a snapshot, looks up the same request ID and follows up in the recovered
thread. The test checks the destination, message contents and counts, then
checks that the panel still shows the same offline draft.

The build script runs the handoff tests on the JVM and stages the linked client
with the driver. The driver has no network permission. This checks compatibility
between the saved draft and the linked client using a simulated host. This default test keeps the draft local.

| Host event             | Arguments                                       | Ordered checks                                                                                                                                      |
| ---------------------- | ----------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| `Jelly selection`      | `-e marker ThreadCheck<12 hex> -e phase select` | `page,first_menu,first_preview,first_discard,second_menu,second_preview,second_discard,returned,draft_menu,draft_preview,draft_confirm,instruction` |
| `Jelly draft restored` | `-e marker <same> -e phase reopen`              | `restored,isolated,simulated_link`                                                                                                                  |

Instrumentation must return code `-1` and `result=PASS`. A failure reports
`setup` or one of that phase's checks, with a source line. The guest checks a
70-second deadline in each phase and the host limits each run to 120 seconds.
Keep screenshots and other guest evidence private.

The driver checks the Android accessibility tree. It cannot read private
storage. The host verifies a new boot ID. The guest checks the same marker
suffix in the restored instruction. This covers English
single-word selection only. It does not exercise drag handles, live sites,
posting, a model provider or a remote thread.

## Explicit live runs

The [live runner](../../tools/emulator/live-t3.md) replaces the default phases.
It uses real model capacity. `live_start` reviews the selected word, cancels once and confirms.
`live_next` checks the first response and sends a separately approved question.
`live_done` checks that both answers and the original thread reference are present.

The visual phases enable gesture capture in the app, review and cancel the crop,
then review and approve it. The host verifies an idle outbox after cancellation.
Only after approval does the host claim the image and start the real thread.
The last phase hashes the displayed answer and link together for comparison.
These are automated interactions with the approval UI. The driver never receives the expected color order.
