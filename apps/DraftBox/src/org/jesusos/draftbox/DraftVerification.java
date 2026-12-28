package org.jesusos.draftbox;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;

import java.io.IOException;
import java.util.Map;

/** Read-only check of the saved drafts. Opens no screen and reports no text. */
public final class DraftVerification extends Instrumentation {
    private String expected;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) expected = arguments.getString("expect");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        String failed = "arguments";
        try {
            Map<String, byte[]> drafts = SavedDrafts.parse(expected);
            failed = "read";
            boolean match = SavedDrafts.match(getTargetContext().getFilesDir(), drafts);
            failed = match ? null : "drafts";
            result.putInt("expected", drafts.size());
        } catch (IOException | RuntimeException e) {
            // The stage is enough. Exception messages could contain a draft.
        }
        result.putString("result", failed == null ? "PASS" : "FAIL");
        if (failed != null) result.putString("failed", failed);
        finish(failed == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
