package org.jesusos.assistant.fixture;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.Instant;

/** Signature-protected preview for TestTarget. The simulated recipient exists only in memory. */
public final class DiagnosticActivity extends Activity {
    private DiagnosticReport report;
    private Button approve;
    private boolean decided;

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (approve != null) approve.setEnabled(focused && !decided && !locked());
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (state != null || locked()) {
            finish();
            return;
        }
        try {
            report =
                    new DiagnosticReport(
                            getIntent().getStringExtra("event"),
                            Build.FINGERPRINT,
                            Instant.now(),
                            SystemClock.elapsedRealtime());
        } catch (IllegalArgumentException invalid) {
            finish();
            return;
        }
        getIntent().removeExtra("event");

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(24 * getResources().getDisplayMetrics().density);
        panel.setPadding(margin, margin, margin, margin);
        scroll.addView(panel);
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("Review failure report");
        title.setTextSize(24);
        panel.addView(title);
        TextView recipient = new TextView(this);
        recipient.setText(DiagnosticReport.RECIPIENT);
        panel.addView(recipient);
        TextView notice = new TextView(this);
        notice.setId(R.id.diagnostic_notice);
        notice.setText(
                "Local simulation only. No data leaves this phone. "
                        + "The secret and form contents are omitted. Approval expires in two minutes.");
        panel.addView(notice);
        CheckBox include = new CheckBox(this);
        include.setId(R.id.diagnostic_build);
        include.setText("Include build fingerprint");
        panel.addView(include);
        TextView preview = new TextView(this);
        preview.setId(R.id.diagnostic_preview);
        preview.setText(report.preview(false));
        panel.addView(preview);
        include.setOnCheckedChangeListener(
                (box, checked) -> preview.setText(report.preview(checked)));

        approve = new Button(this);
        approve.setEnabled(false);
        approve.setId(R.id.diagnostic_approve);
        approve.setText("Approve simulation");
        approve.setFilterTouchesWhenObscured(true);
        panel.addView(approve);
        Button close = new Button(this);
        close.setId(R.id.diagnostic_cancel);
        close.setText("Cancel");
        close.setOnClickListener(view -> finish());
        panel.addView(close);

        approve.setOnClickListener(
                view -> {
                    decided = true;
                    approve.setEnabled(false);
                    include.setEnabled(false);
                    if (isFinishing()
                            || !hasWindowFocus()
                            || locked()
                            || !report.approve(
                                    recipient.getText().toString(),
                                    preview.getText().toString(),
                                    include.isChecked(),
                                    SystemClock.elapsedRealtime())) {
                        notice.setText("Approval invalid or expired. Nothing sent.");
                    } else {
                        notice.setText(
                                "Simulated receipt · Development\n"
                                        + "E_FIXTURE_01 is the deliberate form failure. Retry the form without "
                                        + "triggering the fault. No report was transmitted or stored.");
                    }
                    close.setText("Close");
                });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        // An overlay can hide the payload without covering the approval button.
        if ((event.getFlags()
                        & (MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
                != 0) {
            if (report != null) report.cancel();
            finish();
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean locked() {
        return !getSystemService(PowerManager.class).isInteractive()
                || getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    @Override
    protected void onPause() {
        if (report != null) report.cancel();
        finish();
        super.onPause();
    }
}
