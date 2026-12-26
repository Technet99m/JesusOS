package org.jesusos.testtarget;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final String ASSISTANT = "org.jesusos.assistant.fixture";
    private static final String EVENT =
            "event=feedback_rejected code=E_FIXTURE_01 "
                    + "secret=JESUSOS_SYNTHETIC_SECRET_DO_NOT_SHARE";

    int submissions;
    private View review;
    private long stoppedByBack = -1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        EditText feedback = findViewById(R.id.feedback);
        TextView status = findViewById(R.id.status);
        review = findViewById(R.id.review_report);
        if (state != null) {
            submissions = state.getInt("submissions");
            review.setVisibility(state.getBoolean("failed") ? View.VISIBLE : View.GONE);
        }

        findViewById(R.id.submit)
                .setOnClickListener(
                        v -> {
                            if (feedback.getText().toString().trim().isEmpty()) {
                                feedback.setError(getString(R.string.empty));
                                return;
                            }
                            feedback.getText().clear();
                            review.setVisibility(View.GONE);
                            status.setText(getString(R.string.recorded, ++submissions));
                        });
        findViewById(R.id.inject_fault)
                .setOnClickListener(
                        v -> {
                            Log.e("JesusOSTestTarget", EVENT);
                            status.setText(R.string.failure);
                            review.setVisibility(View.VISIBLE);
                        });
        review.setOnClickListener(
                v -> {
                    // An explicit package name alone does not establish the recipient's identity.
                    if (getPackageManager().checkSignatures(getPackageName(), ASSISTANT)
                            != PackageManager.SIGNATURE_MATCH) {
                        status.setText(R.string.unavailable);
                        return;
                    }
                    try {
                        startActivity(
                                new Intent()
                                        .setClassName(ASSISTANT, ASSISTANT + ".DiagnosticActivity")
                                        .putExtra("event", EVENT));
                    } catch (ActivityNotFoundException | SecurityException e) {
                        status.setText(R.string.unavailable);
                    }
                });
        CheckBox visual = findViewById(R.id.visual);
        visual.setOnCheckedChangeListener(
                (button, checked) ->
                        findViewById(R.id.form)
                                .setImportantForAccessibility(
                                        checked
                                                ? View
                                                        .IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO));
        findViewById(R.id.open_comments)
                .setOnClickListener(v -> startActivity(new Intent(this, CommentsActivity.class)));
        findViewById(R.id.open_protected)
                .setOnClickListener(v -> startActivity(new Intent(this, ProtectedActivity.class)));
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        PhoneUseBridge.onUserInput(this);
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        boolean stopped = PhoneUseBridge.onUserInput(this);
        // Back cancels an active session. Don't also throw away the form and its
        // draft on that very same press. The next Back is normal navigation.
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (stopped) stoppedByBack = event.getDownTime();
            if (event.getDownTime() == stoppedByBack) {
                if (event.getAction() == KeyEvent.ACTION_UP) stoppedByBack = -1;
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("submissions", submissions);
        state.putBoolean("failed", review.getVisibility() == View.VISIBLE);
    }
}
