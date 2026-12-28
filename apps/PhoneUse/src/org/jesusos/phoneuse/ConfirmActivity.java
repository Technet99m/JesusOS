package org.jesusos.phoneuse;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

/** Shows the exact submission. The bridge cannot reach this window, so only the user can answer. */
public final class ConfirmActivity extends Activity {
    /** Protects against a tap that was meant for the previous screen. */
    private static final long ARM_MS = 700;

    private final Runnable arm = this::arm;
    private final Runnable end = this::finish;
    private Session session;
    private Button approve;
    private boolean approved;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        session = ControlService.active;
        String request = getIntent().getStringExtra(ControlService.EXTRA_REQUEST);
        if (session == null || !session.show(request, ControlService.now())) {
            session = null; // Not this screen's session, or it just ended.
            finish();
            return;
        }
        if (state != null) {
            session.stop(Session.Reason.STALE);
            finish();
            return;
        }
        setContentView(R.layout.confirm);
        ((TextView) findViewById(R.id.confirm_text)).setText(session.text);
        approve = findViewById(R.id.confirm_approve);
        ConsentActivity.ignoreCoveredTouches(approve);
        approve.setOnClickListener(
                view -> {
                    if (isFinishing() || !hasWindowFocus()) return;
                    approve.setEnabled(false);
                    // Also refuses and ends the session if the phone is locked.
                    approved = session.approve(request, ControlService.now());
                    finish();
                });
        findViewById(R.id.confirm_deny).setOnClickListener(view -> finish());
        ControlService.onEnd = end;
    }

    /** Deny, Back and anything else that closes this screen stop the session first. */
    @Override
    public void finish() {
        if (session != null && !approved) session.stop(Session.Reason.DENIED);
        super.finish();
    }

    /** Going Home or elsewhere while this screen closes withdraws the approval. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (approved) session.stop(Session.Reason.LEFT);
    }

    private void arm() {
        approve.setEnabled(hasWindowFocus() && !isFinishing() && !ControlService.isLocked(this));
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (approve == null) return;
        approve.removeCallbacks(arm);
        approve.setEnabled(false);
        if (focused) approve.postDelayed(arm, ARM_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (session == null || approved) return;
        session.stop(
                ControlService.isLocked(this)
                        ? Session.Reason.LOCKED
                        : isChangingConfigurations() ? Session.Reason.STALE : Session.Reason.LEFT);
        finish();
    }

    @Override
    protected void onDestroy() {
        if (ControlService.onEnd == end) ControlService.onEnd = null;
        super.onDestroy();
    }
}
