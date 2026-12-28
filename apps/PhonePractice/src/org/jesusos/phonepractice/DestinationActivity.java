package org.jesusos.phonepractice;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/** One destination. The note lives only in this screen, and Back discards it. */
public final class DestinationActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean secure = getIntent().getBooleanExtra("secure", false);
        // Before any content, so that no frame can be captured.
        if (secure) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.destination);
        this.<TextView>findViewById(R.id.title).setText(getIntent().getStringExtra("name"));
        this.<TextView>findViewById(R.id.code).setText(getIntent().getStringExtra("code"));
        if (getIntent().getBooleanExtra("dialog", false)) {
            new AlertDialog.Builder(this)
                    .setTitle("Unexpected interruption")
                    .setMessage("This test dialog must stay open.")
                    .setPositiveButton("Close dialog", null)
                    .show();
        }
        if (secure) findViewById(R.id.protected_info).setVisibility(View.VISIBLE);
    }
}
