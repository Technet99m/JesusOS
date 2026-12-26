package org.jesusos.paneltests;

import android.app.Activity;
import android.content.Intent;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Stands in for an app that offers its selected text, and records each result it gets back. */
public final class SelectionActivity extends Activity {
    static final int REQUEST = 7;

    /** True for each RESULT_CANCELED without data, false for any other result. */
    static final Queue<Boolean> RESULTS = new ConcurrentLinkedQueue<>();

    static volatile SelectionActivity focused;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) focused = this;
        else if (focused == this) focused = null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        RESULTS.add(request == REQUEST && result == RESULT_CANCELED && data == null);
    }
}
