package android.app;

import android.content.Context;

public class Activity extends Context {
    public boolean finished;

    protected void onResume() {}

    public final void resume() {
        onResume();
    }

    public void finish() {
        finished = true;
    }
}
