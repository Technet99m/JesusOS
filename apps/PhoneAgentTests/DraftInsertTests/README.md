# Draft insertion regression

Use only the project runner on a disposable x86_64 userdebug guest with the built-in assistant, enabled Phone Use, a test-only [Draft Box](../../DraftBox/README.md) and synthetic data. This client targets the assistant so Android supplies its real caller identity. It never instruments the controller. Build separately with `apps/Assistant/build.sh "$out" apps/PhoneAgentTests/DraftInsertTests` and sign with the same disposable image test key as the assistant. Never include this APK in a product.

1. Open an empty Draft Box editor and check its recipient and incoming question. Record the recipient ID and a fresh 12-character lower-case hexadecimal seed.
2. Run the instrumentation inside the guest through the guarded runner with `am instrument -w -r --user 0 -e seed "$seed" -e phase replace org.jesusos.draftinserttests/.DraftInsertTests`. Require `result=PASS` and instrumentation code -1. The test checks an unbound request, a mismatched ID, a first write, replay, cancellation and a shorter replacement.
3. Check the visible editor now holds exactly `Thanks $seed`. Go Back to the list. Use Draft Box's separate read-only verifier with exactly one expected recipient and the UTF-8 text above. The verifier checks all saved files and fails on extra drafts.
4. For takeover, start on an empty editor with `-e phase takeover`. After the instrumentation reports `phase=takeover`, tap the incoming question once within five seconds. Require `afterTouch=stale`, `result=PASS`, code -1 and an unchanged empty field.

This tests the real Android text action through a scripted client. It does not test the answer UI, remote thread, streaming or model decisions.
