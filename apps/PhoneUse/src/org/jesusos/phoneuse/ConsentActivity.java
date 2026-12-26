package org.jesusos.phoneuse;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

/** The only way to start a session. Ignores everything in the launching intent. */
public final class ConsentActivity extends Activity {
    /** Main thread only. */
    static boolean inFront;

    private final Runnable end = this::showResult;
    private TextView result;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.consent);
        ControlService.createChannel(this);
        result = findViewById(R.id.result);
        EditText field = findViewById(R.id.text);
        ignoreCoveredTouches(findViewById(R.id.start));
        findViewById(R.id.start)
                .setOnClickListener(
                        view -> {
                            String text = field.getText().toString();
                            if (!Session.isValidText(text)) {
                                field.setError(getString(R.string.text_invalid));
                            } else if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                                // Granting this does not start a session. The user taps Allow
                                // again.
                                result.setText(R.string.need_notifications);
                                requestPermissions(
                                        new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
                            } else if (!canShowStop()) {
                                result.setText(R.string.need_notifications);
                            } else if (inFront
                                    && ControlService.active == null
                                    && !ControlService.isLocked(this)) {
                                result.setText("");
                                ControlService.start(this, text);
                            }
                        });
    }

    private void showResult() {
        result.setText(ControlService.lastResult);
    }

    private boolean canShowStop() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(ControlService.CHANNEL);
        return manager.areNotificationsEnabled()
                && channel != null
                && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    /** Drops touches while another app's window covers any part of this one. */
    static void ignoreCoveredTouches(View view) {
        int covered =
                MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        view.setOnTouchListener((button, event) -> (event.getFlags() & covered) != 0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        if (!ControlService.lastResult.isEmpty()) result.setText(ControlService.lastResult);
        ControlService.onEnd = end;
    }

    @Override
    protected void onPause() {
        inFront = false;
        ControlService.onConsentLeft(this);
        if (ControlService.onEnd == end) ControlService.onEnd = null;
        super.onPause();
    }
}
