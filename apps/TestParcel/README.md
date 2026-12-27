# Test Parcel

This disposable, test-only app gives an update test a visible before and after.
It has one screen, no permissions, no network access and no stored data. Keep it
out of the platform image.

| APK           | Version code | Version name | `status` at launch | `status` after tapping `track` |
| ------------- | ------------ | ------------ | ------------------ | ------------------------------ |
| `failing.apk` | 1            | `failing`    | `Ready`            | `Pending`                      |
| `fixed.apk`   | 2            | `fixed`      | `Ready`            | `Delivered`                    |

The activity is `org.jesusos.testparcel/.MainActivity`. The **Track** button is
`org.jesusos.testparcel:id/track` and the result is
`org.jesusos.testparcel:id/status`. The variants share all code and differ only in
their version and the `tracked` string in [variants](variants). Recreating the
activity, for example by rotating the phone, returns `status` to `Ready`.

## Build and check

Set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a
private output directory outside the checkout. From the repository root, run

```sh
apps/TestParcel/build.sh "$out"
```

The script needs no network or device. It uses the
[shared builder](../Assistant/build.sh), checks both APKs and prints their SHA-256
sums. The checks cover signatures, identity, versions, the test-only flag, the
launcher activity, resource IDs, text and the absence of permissions. They do not
run the app.

Each run signs both APKs with a new key, then deletes the key. `fixed.apk` can
therefore update `failing.apk` from the same run only. The sums change on every
run. Intermediate files stay in `$out/stage.*`.

## Try the update

On a disposable emulator without an earlier Test Parcel, run

```sh
adb install -t "$out/failing.apk"
adb shell am start -W -n org.jesusos.testparcel/.MainActivity
# Tap Track and expect Pending.
adb install -r -t "$out/fixed.apk"
adb shell am start -W -n org.jesusos.testparcel/.MainActivity
# Expect Ready. Tap Track and expect Delivered.
```
