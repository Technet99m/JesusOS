# Contact verification test

This test-only APK independently checks the result of a Phone Use task that
creates one fictional contact, **Test Person** with **+1 202-555-0147**, or
that edits the same contact on a guest already seeded with it. It
instruments its own process and requests only `READ_CONTACTS`. It never writes
contacts, has no network access and reports no names or numbers.

Use it only on a fresh, disposable API 37 `lineage_sdk_phone_x86_64` userdebug
emulator with the owner in the foreground, no accounts and no personal data.
Keep it out of the system image.

## Build

Set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a
private directory `$out` outside the checkout. It will contain a signing key.

```sh
apps/Assistant/build.sh "$out" apps/ContactVerificationTests
```

## Run the create check

Set `serial` to the emulator's serial. Both phases need the same run ID and
the same installation, because `before` saves a private receipt that `after`
requires. Do not reinstall or clear the app between them.

```sh
pkg=org.jesusos.contactverificationtests
run=$(openssl rand -hex 16)
adb -s "$serial" install -t --user 0 "$out/ContactVerificationTests.apk"
adb -s "$serial" shell pm grant --user 0 $pkg android.permission.READ_CONTACTS
adb -s "$serial" shell am instrument -w -r --user 0 -e phase before -e run "$run" \
    $pkg/.ContactVerificationTests
```

Leave Contacts unopened, notification permission untouched and the storage
default unset. Enable the floating Phone Use accessibility shortcut. The
[development Contacts patch](../../ui/ask/README.md) uses device storage for
this insert without changing the default. Other Android dialogs still stop
the task. Check for partial changes before retrying.

In a local T3 conversation, ask “Add a new contact for Test Person using
+1 202-555-0147”. Leave the phone untouched and wait for
the agent to verify the detail screen. Run this independent check afterward.

```sh
adb -s "$serial" shell am instrument -w -r --user 0 -e phase after -e run "$run" \
    $pkg/.ContactVerificationTests
adb -s "$serial" uninstall --user 0 $pkg
```

## Run the edit check

Use a disposable guest whose only contact is the seeded **Test Person** record,
with one name, one phone number and nothing else. The test does not seed it.
These phases do not need `before` or `after`. Install the APK and grant the
permission as above, choose a new `run`, then check and remember the contact:

```sh
adb -s "$serial" shell am instrument -w -r --user 0 -e phase seeded -e run "$run" \
    $pkg/.ContactVerificationTests
```

Have Phone Use change the last name to **Example** and add a photo. Once the
contact is saved, run the second phase with the same run ID and installation:

```sh
adb -s "$serial" shell am instrument -w -r --user 0 -e phase edited -e run "$run" \
    $pkg/.ContactVerificationTests
adb -s "$serial" uninstall --user 0 $pkg
```

`seeded` saves the contact's IDs only in the test app's private receipt. Running
`before` or `seeded` clears any earlier receipt.

## Results

Check the output, not the exit status of `adb`. A pass requires `result=PASS`,
the requested `phase`, `INSTRUMENTATION_CODE: -1` and the matching `contacts`
value: `empty` for `before`, `exact` for `after`, `seeded` for `seeded` or
`edited` for `edited`. A failure reports `result=FAIL` and a
fixed `failed` stage with code `0`.

## Checks

- `before` requires no raw contacts, contacts, phone records or other contact data.
- `after` requires exactly one raw contact, one contact, one name and one phone
  record, all belonging together. It checks twice, two seconds apart.
- `seeded` applies the same record rules as `after`, once, and saves the contact
  and raw contact IDs.
- `edited` requires those same IDs, first name Test, last name Example, no middle
  name, the same number and exactly one photo. The thumbnail, and the full-size
  photo if one was saved, must decode. It checks twice, two seconds apart.
- The number may contain spaces, parentheses, dots and hyphens. The `+1` is required.
- The contact must have no account or use the device's local account.
- Any other field, such as an email address, fails at the `data` stage. So does a
  photo, except in `edited`.

The test reads the default address book only. It does not check the owner's
profile card, unimported SIM contacts or whether accounts exist without contacts. It also
cannot tell who created or edited the contact, or whether the photo shows the
right picture. Confirm those from the Phone Use run.

The host test covers the name, number and account rules:

```sh
work=$(mktemp -d "$out/check.XXXXXXXX")
javac --release 11 -Xlint:all -Werror -d "$work" \
    apps/ContactVerificationTests/src/org/jesusos/contactverificationtests/Expected.java \
    apps/ContactVerificationTests/tests/org/jesusos/contactverificationtests/ExpectedTest.java
java -cp "$work" org.jesusos.contactverificationtests.ExpectedTest
```
