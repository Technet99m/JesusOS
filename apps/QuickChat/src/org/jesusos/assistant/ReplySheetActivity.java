package org.jesusos.assistant;

import android.app.Activity;
import android.os.Bundle;

/** A regular dialog when Android won't show a floating prompt over another app. */
public final class ReplySheetActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setFinishOnTouchOutside(true);
        if (AssistActivity.unlocked(this)) LiveReply.get(this).attach(this);
    }

    @Override
    protected void onPause() {
        LiveReply.get(this).detach(this);
        super.onPause();
    }
}
