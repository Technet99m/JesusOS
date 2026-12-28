package org.jesusos.draftinserttests;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import java.util.UUID;

/** Signed test-only client. Only operates on the synthetic Draft Box on the disposable emulator. */
public final class DraftInsertTests extends Instrumentation {
    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
    private String seed;
    private String phase;
    private final Bundle report = new Bundle();

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) {
            seed = args.getString("seed");
            phase = args.getString("phase", "replace");
        }
        start();
    }

    @Override
    public void onStart() {
        try {
            if (!"userdebug".equals(Build.TYPE)
                    || !"lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                    || !("goldfish".equals(Build.HARDWARE) || "ranchu".equals(Build.HARDWARE))
                    || seed == null
                    || !seed.matches("[a-f0-9]{12}")) throw new IllegalArgumentException();
            String id = UUID.randomUUID().toString();
            Bundle target = new Bundle();
            target.putString("package", "org.jesusos.draftbox");
            Bundle text = new Bundle();
            text.putString("text", "This is my first reply " + seed);
            check("noGrant", "applyDraft", id, text, "stale");
            String source = UUID.randomUUID().toString();
            String expected = "remembered";
            if ("protected".equals(phase) || "ambiguous".equals(phase) || "occupied".equals(phase))
                expected = phase;
            if ("controls".equals(phase) || "search".equals(phase) || "unfocused".equals(phase))
                expected = "ambiguous";
            long start = SystemClock.elapsedRealtime();
            check("source", "rememberDraft", source, target, expected);
            report.putLong("snapshotMs", SystemClock.elapsedRealtime() - start);
            target.putString("source", UUID.randomUUID().toString());
            check("forged", "prepareDraft", id, target, "stale");
            target.putString("source", source);
            if (!"remembered".equals(expected)) {
                check("refused", "prepareDraft", id, target, "stale");
                check("afterRefusal", "applyDraft", id, text, "stale");
            } else if ("switch".equals(phase) || "stale".equals(phase) || "edited".equals(phase)) {
                if ("edited".equals(phase)) {
                    check("ready", "prepareDraft", id, target, "ready");
                    check("first", "applyDraft", id, text, "applied");
                    id = UUID.randomUUID().toString();
                }
                Thread.sleep(6000);
                check("changed", "prepareDraft", id, target, "stale");
                check("afterChange", "applyDraft", id, text, "stale");
            } else if ("invalid".equals(phase)) {
                check("ready", "prepareDraft", id, target, "ready");
                Bundle invalid = new Bundle();
                invalid.putString("text", "\u200c\u200d");
                check("invisible", "applyDraft", id, invalid, "invalid");
                check("consumed", "applyDraft", id, text, "stale");
            } else if ("takeover".equals(phase)) {
                check("ready", "prepareDraft", id, target, "ready");
                Bundle waiting = new Bundle();
                waiting.putString("phase", "takeover");
                sendStatus(1, waiting);
                Thread.sleep(5000);
                check("afterTouch", "applyDraft", id, text, "stale");
            } else if ("replace".equals(phase)
                    || "shortcut".equals(phase)
                    || "recapture".equals(phase)
                    || "delayed".equals(phase)
                    || "accessory".equals(phase)
                    || "long".equals(phase)
                    || "keyboard".equals(phase)) {
                if ("recapture".equals(phase)) {
                    // The switch fixture changes the recipient but reuses the same Android editor.
                    Thread.sleep(6000);
                    Bundle second = new Bundle();
                    second.putString("package", "org.jesusos.draftbox");
                    String nextSource = UUID.randomUUID().toString();
                    check("recaptured", "rememberDraft", nextSource, second, "remembered");
                    check("late", "prepareDraft", id, target, "stale");
                    check("lateWrite", "applyDraft", id, text, "stale");
                    target.putString("source", nextSource);
                    id = UUID.randomUUID().toString();
                    text.putString("text", "New question for the second chat " + seed);
                }
                if ("delayed".equals(phase)) {
                    // The source outlives a long reply. This is idle time, not a streaming test.
                    Thread.sleep(330_000);
                    report.putLong("firstDelayMs", SystemClock.elapsedRealtime() - start);
                }
                if ("keyboard".equals(phase)) {
                    Bundle waiting = new Bundle();
                    waiting.putString("phase", "keyboard");
                    sendStatus(1, waiting);
                    Thread.sleep(1500);
                }
                check("ready", "prepareDraft", id, target, "ready");
                check("wrong", "applyDraft", UUID.randomUUID().toString(), text, "stale");
                check("first", "applyDraft", id, text, "applied");
                // A new gesture comes after the Stop overlay has left the window list.
                Thread.sleep(600);
                Bundle gesture = new Bundle();
                gesture.putString("package", "org.jesusos.draftbox");
                check(
                        "newGesture",
                        "rememberDraft",
                        UUID.randomUUID().toString(),
                        gesture,
                        "occupied");
                if ("shortcut".equals(phase)) {
                    gesture.putString("source", UUID.randomUUID().toString());
                    check(
                            "wrongSource",
                            "rememberDraft",
                            UUID.randomUUID().toString(),
                            gesture,
                            "occupied");
                    String probe = UUID.randomUUID().toString();
                    check("sameEditor", "rememberDraft", probe, target, "same");
                    // A match keeps the original handle. The probe must not mint a second one.
                    gesture.putString("source", probe);
                    check(
                            "noAlias",
                            "prepareDraft",
                            UUID.randomUUID().toString(),
                            gesture,
                            "stale");
                    check("noPermit", "applyDraft", probe, text, "stale");
                }
                text.putString("text", "Should not be inserted " + seed);
                check("replay", "applyDraft", id, text, "stale");
                check("reuse", "prepareDraft", id, target, "duplicate");
                id = UUID.randomUUID().toString();
                check("second", "prepareDraft", id, target, "ready");
                check("cancel", "cancelDraft", id, null, "stopped");
                check("cancelled", "applyDraft", id, text, "stale");
                id = UUID.randomUUID().toString();
                if ("delayed".equals(phase)) {
                    check("pending", "prepareDraft", id, target, "ready");
                    Thread.sleep(32_000);
                    check("expired", "applyDraft", id, text, "stale");
                    check("expiredReplay", "prepareDraft", id, target, "duplicate");
                    id = UUID.randomUUID().toString();
                }
                check("followup", "prepareDraft", id, target, "ready");
                text.putString("text", "Thanks " + seed);
                check("short", "applyDraft", id, text, "applied");
                check("duplicate", "applyDraft", id, text, "stale");
            } else throw new IllegalArgumentException();
            report.putString("result", "PASS");
            finish(Activity.RESULT_OK, report);
        } catch (Exception failed) {
            report.putString("result", "FAIL");
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void check(String step, String op, String id, Bundle data, String expected) {
        Bundle result = getTargetContext().getContentResolver().call(TASKS, op, id, data);
        String actual = result == null ? "absent" : result.getString("state", "unknown");
        report.putString(step, actual);
        if (!expected.equals(actual)) throw new IllegalStateException();
    }
}
