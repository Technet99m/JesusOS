# Select two comments in Jelly

This test-only APK instruments its own process on an English API 37 Lineage
phone emulator. It needs the system copies of Jelly and JesusAssistant, a fresh
unlocked user 0 without a lock credential, and no other tests on the same boot.
It declares no permissions or exported activities. Keep it out of the image.

Build with SDK platform 35 and build-tools 35.0.0. Set `ANDROID_PRODUCT_OUT` to
the integrated emulator product and `run` to its build receipt directory.
From the manifest checkout, run

```sh
out=$(mktemp -d ../jelly-selection.XXXXXXXX)
apps/Assistant/build.sh "$out" apps/JellySelectionTests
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

A successful `Jelly selection` event has these ordered checks

```text
page,first_menu,first_preview,first_discard,second_menu,second_preview,second_discard,returned
```

Instrumentation must return code `-1` and `result=PASS`. A failure reports a
known stage and source line when available. The guest checks a 55-second deadline
and the host limits instrumentation to 120 seconds. Keep screenshots and other
guest evidence private.

Discard checks that the preview closes and the original comments are visible.
The driver cannot inspect private drafts. This covers English single-word
selection only. It does not exercise drag handles, live sites, posting, a
model provider or a remote thread.
