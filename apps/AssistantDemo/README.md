# JesusOS Demo

Use this **offline recording fixture** on a disposable emulator with a clean synthetic background. The panels are translucent. The foreground and anything visible behind it can appear in the recording. Never open personal data during a take.

The launcher always starts with a synthetic Riverstone selection. Both instructions are fixed. Confirm plays the previously recorded answers locally. The thread name is synthetic. The optional image is reconstructed from the five reported colors. This demo provides no evidence of a fresh screenshot, live inference or delivery. See the [live lab](../../tools/emulator/live-t3.md) for that workflow.

## Build outside the checkout

Use Bun, JDK 21, an Android SDK with platform 35 and build-tools 35.0.0, and the [fixture build dependencies](../Assistant/README.md). The package check also uses unzip and strings.

```sh
out=$(mktemp -d "${TMPDIR:?set a private scratch directory}/assistant-demo.XXXXXXXX")
bun apps/AssistantDemo/build.ts "$out"
apps/AssistantDemo/check.sh "$out/AssistantDemo.apk"
```

Transfer only `AssistantDemo.apk`. Keep the output directory private. It contains intermediate files and the local fixture signing key. Reuse that directory when building an update signed with the same key.

## Record

Launch **JesusOS Demo** (`org.jesusos.assistant.demo/.ShareActivity`). The launcher ignores external text and attachments.

1. Tap **Create draft** to see Riverstone and “follow up on this comment”.
2. Tap **Review request**, then **Confirm**. The recorded reply asks “What inspired you to choose Riverstone?”
3. Tap **Review follow-up**, then **Confirm** to see “The selected word was Riverstone.” on the same demo thread.
4. For the separate image example, open **Image lab** from the panel, tap **Review**, then **Confirm**. Scroll to see the recorded answer. Clearing **Include source** omits the Browser prefix.

Cancel returns to the preview. A review expires after 30 seconds and is cancelled if it loses focus. Close the panel before starting another take. Each new draft replaces the previous demo draft.

## Isolation and host tests

The build copies an allowlist of production UI classes and resources into a fresh private directory. It changes the package, removes secure window flags only from these copies, substitutes fixed inputs and local replies, and omits capture, picker, provider and voice services. Each source replacement must match once. Recheck those boundaries whenever the production panel changes. The demo has its own manifest, requests no permissions and has no product build hook. The integrated assistant retains its secure windows.

For the JVM replay checks, use the phone build’s implementation of `org.json` before the SDK stubs. Set `ANDROID_BUILD_TOP` to the built platform checkout. Use a fresh output from the build above.

```sh
json="$ANDROID_BUILD_TOP/out/soong/.intermediates/libcore/core-libart/android_common_apex31/javac/core-libart.jar"
classes=$(find "$out" -name classes.jar -print -quit)
cp="$classes:$json:$ANDROID_HOME/platforms/android-35/android.jar"
javac --release 11 -classpath "$cp" -d "$out/tests" apps/AssistantDemo/tests/ReplayTest.java
java -classpath "$out/tests:$cp" org.jesusos.assistant.demo.ReplayTest
```
