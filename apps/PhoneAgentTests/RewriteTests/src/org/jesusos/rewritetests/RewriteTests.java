package org.jesusos.rewritetests;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import java.util.UUID;

/** Exercises only Draft Box with known synthetic text on a disposable development image. */
public final class RewriteTests extends Instrumentation {
    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
    private final Bundle report = new Bundle();
    private String scenario;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        scenario = args == null ? null : args.getString("scenario");
        start();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private Bundle expect(String step, String method, String id, Bundle args, String expected) {
        Bundle result = getTargetContext().getContentResolver().call(TASKS, method, id, args);
        String state = result == null ? "missing" : result.getString("state", "unknown");
        report.putString(step, state);
        if (!expected.equals(state)) throw new IllegalStateException();
        return result;
    }

    @Override
    public void onStart() {
        try {
            boolean range = "selection".equals(scenario);
            if (!"userdebug".equals(Build.TYPE)
                    || !"lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                    || !("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE))
                    || !(range || "message".equals(scenario))) throw new IllegalArgumentException();

            String handle = id();
            Bundle target = new Bundle();
            target.putString("package", "org.jesusos.draftbox");
            Bundle preview = expect("preview", "inspectDraft", handle, target, "rewrite");
            if (preview.size() != 3
                    || range != preview.getBoolean("selection")
                    || !(range ? "own" : "My own draft").equals(preview.getString("excerpt")))
                throw new IllegalStateException();

            Bundle edit = new Bundle();
            edit.putString("text", "Привіт 🌍\nДо завтра");
            expect("noPermit", "applyDraft", handle, edit, "stale");
            target.putString("source", handle);
            String first = id();
            expect("prepare", "prepareDraft", first, target, "ready");
            expect("replace", "applyDraft", first, edit, "applied");
            expect("noReplay", "applyDraft", first, edit, "stale");
            expect("noUndoPermit", "undoDraft", first, null, "stale");
            String undo = id();
            expect("prepareUndo", "prepareDraft", undo, target, "ready");
            expect("undo", "undoDraft", undo, null, "applied");
            expect("noUndoReplay", "undoDraft", undo, null, "stale");
            expect("retired", "prepareDraft", id(), target, "stale");
            report.putString("result", "PASS");
            finish(Activity.RESULT_OK, report);
        } catch (RuntimeException failed) {
            report.putString("result", "FAIL");
            finish(Activity.RESULT_CANCELED, report);
        }
    }
}
