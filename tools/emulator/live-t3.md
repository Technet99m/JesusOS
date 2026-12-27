# Live T3 lab on the integrated phone

This optional run uses real model capacity. The default smoke tests never send
a prompt. Only use a disposable English userdebug phone, synthetic content,
an authorized T3 installation on render-farm and a new, empty lab project.
The server controls the runtime. It may grant full access to the host. The
prompt asks for limited behavior but cannot enforce a sandbox. Never use
private input, a working repository or a personal project.

## Pin the destination

Use a dedicated empty folder outside Git, owned by the operator with mode
`0700`. Register it in T3 as **JesusOS Lab** with no scripts. In the intended
environment read its metadata with `t3_project_read`. The CLI tested here
(0.1.18) cannot look up a project's title. Check the ID, workspace and
settings in T3 immediately before each run. Do not allow concurrent changes.

In a private directory outside the workspace and checkout, save these exact
fields in a file owned by you with mode `0600`. Replace the placeholders.
Use an existing thread in another project on the same server as the anchor.
The relay checks its ID and environment link without requesting messages.

```json
{
  "environmentId": "<environment UUID>",
  "anchorThreadId": "<existing thread ID>",
  "project": {
    "id": "mcp:<project UUID>",
    "title": "JesusOS Lab",
    "workspaceRoot": "/absolute/path/to/empty/lab",
    "scripts": [],
    "deletedAt": null,
    "archivedAt": null
  }
}
```

The relay checks the operator's pins, environment name, anchor and empty
thread lists by ID and by path. The project metadata comes from the supplied
file. Empty lists alone cannot prove the path maps to the ID. A successful
preflight exclusively creates a sibling `.used` marker. Keep it. After a
lost receipt, check the project for the request ID before considering another
trial. The CLI provides no cross-process idempotency key. There is no automatic
retry of a launch or send.

## Choose one run

Start from the [emulator setup](README.md#test-the-built-image). Set
`ANDROID_PRODUCT_OUT` to the integrated product and put the authenticated
`t3` CLI on the host PATH. Keep the evidence, APKs, lab file and workspace
separate. Only IDs and test artifacts belong here. Never pass sign-in data.

```sh
export JESUSOS_LAB_FILE=/absolute/private/lab.json
export JESUSOS_LAB_PROJECT='mcp:<project UUID>'
export JESUSOS_LAB_ENVIRONMENT='<environment UUID>'
apps/JellySelectionTests/build.sh "$apks"
bun tools/emulator/smoke.ts --kind lineage --boots 1 --provision \
  --checksums "$run/images.sha256" --out "$evidence" \
  --live-t3 "$JESUSOS_LAB_PROJECT" --jelly-selection "$apks"
```

- **Text** selects Riverstone in Jelly, chooses **New local draft**, enters
  “follow up on this comment”, cancels the first review and approves a new one.
  The assistant shows the answer and thread reference. A new approval sends
  “What was the selected word?” to that thread without repeating the quote.
- **Image** adds `--visual-t3` to the command. The driver opts in to gesture
  screenshots, temporarily assigns the assistant role and grants the Android
  screen context request if needed. The Android assist gesture over Jelly
  supplies a screenshot. The phone extracts its five-color panel and shows
  only the outgoing pixels enlarged. The test cancels review, checks the
  outbox, then confirms a new review.
  The host checks the source and all pixels, compares the model's response with
  the randomly chosen order, and checks the displayed answer and thread link
  by digest. The role is removed on exit. The guest is disposable.
- **Manual** replaces `--jelly-selection "$apks"` with `--manual-t3` on a
  dedicated local X display with an empty clipboard. No UI driver is installed.
  Follow the same steps in the emulator window. For the image run, open
  **Image lab**, enable gesture screenshots and return to Jelly when prompted.
  If Android requires a second approval, use **Review Android screen access**
  in Image lab, decide in the Android permission dialog, and return to Jelly.
  Denying permission ends the gesture trial without sending an image.
  Wait for the assistant, then review or remove the crop. The host waits up to
  three minutes for each approval and leaves the result visible for 30 seconds.

For a separate offline picker check, replace `--live-t3 "$JESUSOS_LAB_PROJECT"`
with `--photo-picker` and keep `--jelly-selection "$apks"`. This run inserts
one synthetic image into MediaStore on a fresh emulator and uses the system
picker to select it. It removes the source, cancels the review, removes the
image and checks for an empty outbox. It never launches a model or presses
Confirm and deletes only its own MediaStore item.

## Verify a visual result

Check the private event record for the empty outbox after cancellation,
the accepted thread, a matching result, the phone's `visual_done` phase
and role restoration. Open the recorded thread and verify that the viewer
read the temporary file. The question provides the source label and package.
Only the image supplies the random order.

Two SHA-256 values let you check the response without retaining a screenshot.

- For `pixelsSha256`, expand the five reported colors into solid 30 × 60
  bars. Hash the 150 × 60 RGB bytes in row order, without alpha or headers.
  Each channel is either 0 or 255.
- For `displaySha256`, hash the UTF-8 reply with outer whitespace trimmed,
  one newline and the exact `t3-thread://` link. The phone independently
  reads both fields from the result screen and checks that digest.

## Data handling

The product has no network permission. A shell-only content provider accepts
requests from the owned emulator bridge. The relay checks the boot ID, shell
UID, active user, SELinux and product. Its text allowlist covers only the two
requests above. The image allowlist accepts one opaque panel of five adjacent
solid bars. Only the color order varies. No page URL, view hierarchy, other
windows, original photo, filename or image metadata is sent.

The CLI has no attachment flag. The relay writes a private PNG of the exact
approved crop in a fresh directory under the lab, asks the agent to view that
file, then removes the file and directory on normal success or failure. A hard
kill can leave them behind. Inspect the dedicated workspace before reuse.
T3 and the provider may retain the prompt, file path, viewed image and answer.
The phone receives the answer over the authenticated emulator bridge. Live
runs skip screenshot logging. Keep local evidence private. A confirmed remote
run can continue after the phone disconnects.
