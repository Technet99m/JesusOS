# Tunnel profile runtime tests

This test-only APK runs the unmodified [profile](../profiles/README.md), [policy](../policy/README.md) and [store](../store/README.md) libraries on Android, using ART, the platform's own X25519 provider and the real Android Keystore. The [JVM tests](../profiles/check.sh) cannot show that import works with that provider. Their key fixture also casts to `XECPrivateKey`, which Android's Conscrypt keys do not implement.

Keys and configurations are generated for each run. The store checks save them encrypted in the test app's private storage. Each check clears that store before and after it runs. Tunnels use the in-memory `FakeBackend` from the JVM tests. The app requests no permissions, opens no sockets and creates no VPN. A pass says nothing about packet flow, handshakes, `VpnService`, hardware-backed keys or reboots. A separate runner covers [storage separation between two Android users](#user-isolation).

## Build

Use JDK 21, Android platform 35 and build-tools 35.0.0. Set `ANDROID_HOME` and choose a private directory outside the checkout.

```sh
networking/wireguard/ProfileTests/build.sh "$out"
```

The script does the following.

1. Copies the library, `FakeBackend` and these tests into a new `$out/stage.*` directory.
2. Compiles them against the SDK stubs alone, so a Java API missing from Android 35 fails the build.
3. Runs the import and lifecycle checks on the host JVM. The store checks need a device.
4. Packages and signs with [`apps/Assistant/build.sh`](../../../apps/Assistant/build.sh), then verifies that the APK is test-only, has no permissions and contains exactly the two runners, both targeting this package.

The result is `$out/ProfileTests.apk`. Intermediate files are kept.

## Run

Use a disposable emulator with Android API 33 or later. Allow 60 seconds.

```sh
adb install -t "$out/ProfileTests.apk"
adb shell am instrument -w -r org.jesusos.profiletests/org.jesusos.wireguard.ProfileTests
```

Require these lines and a `hardlink` result of `EACCES`, `EPERM` or `store_rejected`. The shell's exit status alone is not enough. For the API 37 image, also require `INSTRUMENTATION_RESULT: sdk=37`.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: passed=imports,identity,collisions,defaults,resolver,reserve,toggle,roundtrip,atrest,binding,tampering,invalid,interrupted,bounds,removal,logs
INSTRUMENTATION_CODE: -1
```

`provider` names the X25519 provider in use. On failure, `result=FAIL` comes with `failed`, which is `setup` or one of the names above, and `line`, a line in `ProfileChecks.java` or, for a store check, `StoreChecks.java`. An unknown line is 0. No exception text is reported.

## Coverage

| Name          | Checks                                                                                               |
| ------------- | ---------------------------------------------------------------------------------------------------- |
| `imports`     | The derived identity equals the provider's public key. Bad files give a line number only.            |
| `identity`    | A reused private key is rejected, including different key text with the same public identity.        |
| `collisions`  | Repeated IDs, routes and enabled listen ports are rejected before the backend is called.             |
| `defaults`    | Split and default tunnels coexist. A second default is rejected. A one-family default captures both. |
| `resolver`    | One tunnel owns DNS, even after it fails. Another cannot take over the resolver's address.           |
| `reserve`     | Failed, retrying, restarting and blocked tunnels drop traffic instead of using the default tunnel.   |
| `toggle`      | Each of two tunnels turns off and on without stopping or restarting the other.                       |
| `roundtrip`   | Profiles save, replace and load through a new store instance. IDs cannot escape the store directory. |
| `atrest`      | Private files reject links and unsafe modes. The non-exportable key refuses caller IVs.              |
| `binding`     | A file does not load under another ID, even with the right key. Authenticated junk is rejected.      |
| `tampering`   | Damaged data, missing keys and simulated invalidated or unrecoverable key errors fail closed.        |
| `invalid`     | Invalid imports leave saved files and keys alone. Invalid names stay out of the ID list.             |
| `interrupted` | Failed writes preserve saved data and clean up new keys. Retry replaces a stranded key.              |
| `bounds`      | The largest import fits. A 33rd profile is rejected, while replacement still works.                  |
| `removal`     | The key and file are deleted. A recovered copy stays unreadable after the ID is reused.              |
| `logs`        | The app's log contains no generated key, configuration text or backend error text.                   |

Every expected rejection is also checked for sensitive text in its message and stack trace. The log check requires markers from the start and end of the run, so an unreadable or truncated log fails. It covers the test process only, not logs from other processes.

The `hardlink` field distinguishes a successful attempt to create a second link that the store then rejects (`store_rejected`) from a guest that denies link creation (`EACCES` or `EPERM`). In the latter case the test requires an unchanged, readable original and no second link. The store's link-count check is untested on such a guest.

## User isolation

`IsolationTests` checks that the owner (user 0) and one secondary user can each save a profile named `isolation` without seeing or changing the other's. It runs one phase per invocation, and the host chooses the user. `ProfileTests` does not run it.

Use the [emulator runner](../../../tools/emulator/README.md) with the checksummed Lineage image and the APK directory from the build step.

```sh
bun tools/emulator/smoke.ts --kind lineage --out "$evidence" --provision \
    --boots 1 --checksums "$run/images.sha256" --profile-users "$out"
```

The runner checks for an authenticated, unrooted bridge and user 0 alone. It creates a temporary full user, starts it in the background and makes the same test package available there. The app ID must match under both Android users. Before removing the temporary user, the host checks the boot ID, generated name, user ID and ephemeral test flags. It then verifies only user 0 remains. If creation is uncertain or identity changes, the runner fails and shuts down the disposable guest without guessing which user to remove.

The runner invokes these phases in order.

| Phase         | User      | Checks                                                                                  |
| ------------- | --------- | --------------------------------------------------------------------------------------- |
| `owner_seed`  | 0         | The store is empty and the Keystore alias is absent. Then saves and verifies a profile. |
| `other_seed`  | Secondary | The same, while the owner's profile exists under the same ID.                           |
| `owner_check` | 0         | The owner's profile and alias are intact.                                               |
| `other_clear` | Secondary | The secondary user's profile is intact. Then removes it and checks that it is gone.     |
| `owner_clear` | 0         | Verify and remove the owner's profile after the temporary Android user is gone.         |

For every phase the host requires a complete report like this one for `owner_seed`.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: phase=owner_seed
INSTRUMENTATION_RESULT: uid=10123
INSTRUMENTATION_CODE: -1
```

`phase` must match the request. `uid` is the process's own UID, so `uid / 100000` must equal the user ID. On failure, the only results are `result=FAIL`, `failed` and `line`, a line in `IsolationTests.java` or 0. `failed` is `arguments`, `guard`, `empty`, `save`, `verify`, `remove` or `gone`.

Each user gets new random keys and its own routes and DNS server. Seeding also saves a SHA-256 digest of the private key and encrypted file in the app's private storage. Later phases recompute it, so a replaced or re-encrypted profile fails. Configurations, keys and digests are never reported or deliberately logged. Unlike `ProfileTests`, this runner does not audit the log.

Every phase first requires the test-only app with no permissions, an emulator, an unlocked user and the expected kind of user. A failed phase can leave data in that user's store. The runner still attempts removal of a verified temporary user. Use a fresh disposable guest for each retry. Do not run `ProfileTests` between phases, because it clears the store.

A pass covers saved profiles and Keystore entries only. It says nothing about routing, DNS traffic, simultaneous tunnels or `VpnService` in either user, and does not cover managed work profiles. The app sees only its own user's storage, so it does not attempt to open the other user's files.
