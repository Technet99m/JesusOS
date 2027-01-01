# Agents on Android

The full-screen client builds from [T3 Code Mobile android-beta-866](https://github.com/pingdotgg/t3code/tree/c89cf6ea576b86f1bbea7381b76d9f38791cedc4/apps/mobile), version 2.6.2. The phone keeps its existing T3 0.1.18 process, provider CLI, local workspace and SQLite history. Use the [local runtime](../local-agent/README.md) with Quick Chats support. An older runtime without `quickHistory` cannot supply the local environment ID.

## Build a private release input

Use Linux, a trusted build account with no provider credentials, Git, tar, Bash, Python 3, Node 26.14.0, pnpm 12.26.0, JDK 21 with the JDK 17 toolchain available, Android SDK platform 37.0, Build Tools 35–37, NDK 27.1.12297006 and CMake 3.22.1. Set `ANDROID_HOME` and `JAVA_HOME`. The Gradle wrapper uses 9.4.1. The first build needs dependency downloads. With a populated cache, set `JESUSOS_OFFLINE=1` to pass offline mode to pnpm install and Gradle. The app bundles Hermes bytecode and runs without Metro.

Run in the manifest checkout with an absolute private parent directory outside every checkout. Use fresh output directories. To add [one private HTTPS host](../platform/trust.md), set the same `JESUSOS_TRUST` for **both** this build and product staging. The APK then contains the configured hostname and public CA certificate. Keep it private. Each app has its own network security config.

```bash
umask 077
git clone --bare --depth=1 -b android-beta-866 https://github.com/pingdotgg/t3code.git "$private/t3.git"
tools/native-agents/build.sh "$private/t3.git" "$private/mobile-x86" x86_64
tools/native-agents/build.sh "$private/t3.git" "$private/mobile-arm" arm64-v8a
(cd "$private/mobile-x86" && sha256sum -c SHA256SUMS)
```

Review and record the output digest. Pass the matching APK and pin to [product staging](../platform/product.md#include-the-native-mobile-client) on both apply and verify. The Expo release template uses a development signature. Soong replaces it with the configured product signature. Only the emulator uses the public test key. Never install this intermediate file directly on a handset. This build skips the Expo template's release lint tasks. Keep Android checks and the device acceptance pass separate.

For a disposable x86_64 emulator with the matching runtime, re-sign the three APKs with its development image key. Verify each certificate with `apksigner verify --print-certs`. Update PhoneAgent, JesusAssistant and JesusMobile with `adb -s "$serial" install -r`, leaving user data intact. Launch **T3 Code** through the existing assistant icon. Only an unlocked owner on the supported userdebug emulator can use a separately installed mobile client. The handset requires a system app and a private signing identity.

## Integration and rollback

- The launcher still belongs to JesusAssistant. A signature permission guards the mobile entry point, the Binder provider and the assistant callbacks. The provider checks the app identity again after startup. Only the environment ID and phone origin reach the React Native connection catalog. The native transport pins the loopback leaf, adds the session cookie for the exact HTTPS origin, and refuses redirects. The catalog's placeholder bearer value has no server authority.
- The existing sidebar tag filter hides shortcut conversations. The clock opens the assistant's searchable Quick Chat history. Promotion removes the tag in place. The card sends only conversation identifiers to the signed client. Phone Use still requires its own consent and accessibility service. The foreground check identifies a local chat window, not the requesting thread.
- Sign in from Settings → This phone. The assistant owns the provider login. Never enter provider credentials into a chat. Use Settings → Environments to pair a trusted machine separately, over HTTPS or [private HTTP](#pair-over-private-http). The mobile app does not import WebView cookies, pairing secrets, drafts or UI preferences. A missing linked route offers the web client. Previously saved server conversations stay on their original server.
- Settings → This phone → Open web app returns to the existing web client. Android's assistant settings also offer the web client if mobile startup fails. A build omitting both mobile inputs retains the web launcher path. Disable a separately installed mobile package for that user to force rollback. Do not clear app storage or reset the emulator.

## Pair over private HTTP

The app accepts HTTP and WebSocket connections without TLS to literal IPv4 addresses in `10.0.0.0/8`, `172.16.0.0/12` and `192.168.0.0/16`. Host names, public addresses, IPv6 and `100.64.0.0/10` still need HTTPS. The app cannot tell whether a VPN carries the traffic. Without one, the pairing code, session and messages cross that network unencrypted.

Android's network security config cannot express address ranges, so it permits cleartext and the shared React Native client enforces the ranges. This covers fetch, WebSockets and images. Native file transfers, media players and WebViews use their own clients and are not restricted. A build with `JESUSOS_TRUST` replaces this config and stays HTTPS-only.

## Pair through a private HTTPS proxy

When a reverse proxy terminates TLS, preserve the external Host header including any nonstandard port, set `X-Forwarded-Proto: https` at the proxy and forward WebSocket upgrades. The pairing proof must match the public URL. A missing HTTPS scheme at the backend can produce “The environment credential is invalid” even with a valid code. Check the proxy configuration, then generate a fresh code. Keep codes and request headers out of logs.

## Offline regression checks

From the patched export’s `apps/mobile`, run `pnpm exec vp test run --project unit src/state/workspaceModel.test.ts src/state/workspace-connection-atoms.test.ts src/native/pendingPhoneRoute.test.ts src/lib/rootNavigation.test.ts`. When Android reports no network, an enabled and connected loopback workspace still counts as ready. Cached data and disconnected sessions do not. A cold card waits up to 75 seconds for phone registration while saved machines remain usable. A timeout offers the web app without assuming that pairing failed.

The native client asks the provider to recheck its session on the first request after 12 hours or after a gateway rejection. An established socket stays open. The transport never retries the rejected request. Run the interceptor fixture with a Kotlin 2.3 compiler. Set `host_cp` to the colon-separated JVM OkHttp 4.12, Okio 3.6 and Android `json-prebuilt.jar` paths, and `react_api` to the React Android 0.88.1 release API jar from Gradle. This test uses a terminal interceptor and needs no device or listening socket.

```bash
kotlinc tools/native-agents/{JesusPhone,tests/PhoneSessionsTest}.kt \
  -classpath "$host_cp:$react_api:$ANDROID_HOME/platforms/android-37.0/android.jar" \
  -d "$private/sessions.jar"
kotlin -classpath "$private/sessions.jar:$host_cp" com.t3tools.t3code.preview.PhoneSessionsTestKt
```

The [gateway tests](../local-agent/jesusd/README.md#build-and-test) check the pinned server’s HTTP and WebSocket responses after revocation. The [Phone Use checks](../../apps/PhoneAgent/README.md) cover populated chat trees and reject incomplete scans.

## Qualify a pin change

Review upstream changes to registration, authentication, the route controller, the Android entry point and the generated Expo manifest. Refresh [mobile.patch](mobile.patch) against a clean archive and [android.patch](android.patch) against its fresh Expo prebuild. [JesusPhone.kt](JesusPhone.kt) is copied separately. Check each ABI on a new export. Verify the release manifest, bundled JavaScript, native libraries and signing identity.

On an isolated guest with a scripted provider and disposable conversations, record the unmodified web history first. Install without a wipe. Confirm automatic connection, an incremental reply, a cold app restart, a service restart and a second turn in the same thread. Decline an approval and check the result. Exercise a shortcut from a test editor, open the same conversation, confirm hiding, search History and promote. Check that the local chat spans the screen and exposes one `jesus_local_chat` accessibility ID. Lists, settings and linked chats must expose none. Check the web fallback. Never capture pairing, sign-in or real conversation data in test evidence.
