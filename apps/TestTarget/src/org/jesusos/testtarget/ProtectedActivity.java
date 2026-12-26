package org.jesusos.testtarget;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;

public final class ProtectedActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.protected_field);
    }
}
