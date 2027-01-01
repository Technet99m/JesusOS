package org.jesusos.phoneagent;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Shows Android's own dialog for a runtime permission. Only the user can answer it. The permission
 * is fixed here, so a caller can neither name another one nor learn the answer.
 */
public final class ConsentActivity extends Activity {
    private static final String NEARBY = Manifest.permission.BLUETOOTH_CONNECT;

    static Intent nearby(Context context) {
        return new Intent(context, ConsentActivity.class);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // After a rotation Android still shows the dialog and answers the new instance.
        if (saved == null) requestPermissions(new String[] {NEARBY}, 1);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        finish();
    }
}
