package org.jesusos.assistant.fixture;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.Instant;

/** Signature-protected review for TestTarget. Delivers only to a private process in this app. */
public final class DiagnosticActivity extends Activity implements ServiceConnection {
    private static final long ARM_MS = 700;
    private static final long REPLY_MS = 4_000;
    private DiagnosticReport report;
    private Button approve;
    private Button retry;
    private Button close;
    private TextView recipient;
    private TextView notice;
    private TextView preview;
    private DiagnosticRequest request;
    private Messenger service;
    private boolean decided;
    private boolean bound;
    private boolean awaitingService;
    private boolean awaitingReply;
    private final DiagnosticRequest.Delivery delivery = new DiagnosticRequest.Delivery();
    private int operation;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Messenger replies =
            new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private final Runnable timeout = this::timeOut;
    private final Runnable arm = () -> approve.setEnabled(!decided && visible());

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (approve == null) return;
        // A tap intended to dismiss the shade must not immediately approve the report.
        handler.removeCallbacks(arm);
        approve.setEnabled(false);
        if (focused && !decided) handler.postDelayed(arm, ARM_MS);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (state != null || DiagnosticService.locked(this)) {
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
        recipient = new TextView(this);
        recipient.setText(DiagnosticReport.RECIPIENT);
        panel.addView(recipient);
        notice = new TextView(this);
        notice.setId(R.id.diagnostic_notice);
        notice.setText(
                "Local simulation only. Approving sends exactly the text below to a test "
                        + "process in this app. No data leaves this phone. "
                        + "The secret and form contents are omitted. Approval expires in two minutes.");
        panel.addView(notice);
        CheckBox include = new CheckBox(this);
        include.setId(R.id.diagnostic_build);
        include.setText("Include build fingerprint");
        panel.addView(include);
        preview = new TextView(this);
        preview.setId(R.id.diagnostic_preview);
        preview.setText(report.preview(false));
        panel.addView(preview);
        include.setOnCheckedChangeListener(
                (box, checked) -> preview.setText(report.preview(checked)));

        approve = new Button(this);
        approve.setEnabled(false);
        approve.setId(R.id.diagnostic_approve);
        approve.setText("Approve and send to simulation");
        approve.setFilterTouchesWhenObscured(true);
        panel.addView(approve);
        retry = new Button(this);
        retry.setId(R.id.diagnostic_retry);

        retry.setVisibility(View.GONE);
        retry.setFilterTouchesWhenObscured(true);
        panel.addView(retry);
        close = new Button(this);
        close.setId(R.id.diagnostic_cancel);
        close.setText("Cancel");
        close.setOnClickListener(view -> cancel());
        panel.addView(close);

        approve.setOnClickListener(
                view -> {
                    if (decided || !approve.isEnabled() || !visible()) return;
                    decided = true;
                    approve.setEnabled(false);
                    include.setEnabled(false);
                    if (visible()) {
                        request =
                                report.approve(
                                        recipient.getText().toString(),
                                        preview.getText().toString(),
                                        include.isChecked(),
                                        SystemClock.elapsedRealtime());
                    }
                    send();
                });
        retry.setOnClickListener(view -> send());
    }

    /** Starts one attempt. After the first transmission only receipt lookups are allowed. */
    private void send() {
        retry.setEnabled(false);
        if (!sendable()) {
            refuse();
            return;
        }
        notice.setText(
                delivery.attempted()
                        ? "Checking the local receipt…"
                        : "Sending to the simulated thread on this phone…");
        awaitingReply = true;
        handler.postDelayed(timeout, REPLY_MS);
        if (service != null) {
            transmit();
            return;
        }
        awaitingService = true;
        if (!bound) {
            bound = true;
            if (!bindService(
                    new Intent(this, DiagnosticService.class), this, Context.BIND_AUTO_CREATE)) {
                settle();
                notice.setText("The local simulation could not start. Nothing sent.");
            }
        }
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        service = new Messenger(binder);
        // A restarted service must not receive an attempt that has already ended.
        if (awaitingService) transmit();
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        service = null;
    }

    private void transmit() {
        awaitingService = false;
        // The screen may have locked, changed or expired while the process started.
        if (!sendable()) {
            refuse();
            return;
        }
        operation = delivery.claimPayload() ? DiagnosticService.REQUEST : DiagnosticService.LOOKUP;
        Message message = Message.obtain(null, operation);
        message.replyTo = replies;
        Bundle data = new Bundle();
        data.putString("id", request.id);
        if (operation == DiagnosticService.REQUEST) {
            data.putString("recipient", request.recipient);
            data.putString("payload", request.payload);
            data.putLong("expires", request.expires);
        }
        data.putString("digest", request.digest);
        message.setData(data);
        close.setText("Close");
        try {
            service.send(message);
        } catch (RemoteException stopped) {
            service = null;
            settle();
            unconfirmed();
        }
    }

    private boolean receive(Message message) {
        if (!awaitingReply
                || awaitingService
                || message.sendingUid != Process.myUid()
                || message.arg1 == Process.myPid()
                || message.arg2 != operation
                || !request.id.equals(message.getData().getString("id"))) {
            return true;
        }
        if (isFinishing() || DiagnosticService.locked(this)) {
            cancel();
            return true;
        }
        Bundle data = message.getData();
        String diagnosis = data.getString("diagnosis");
        if (message.what != DiagnosticService.RECEIPT
                || diagnosis == null
                || !request.digest.equals(data.getString("digest"))) {
            settle();
            if (operation == DiagnosticService.REQUEST
                    && message.what == DiagnosticService.REFUSED) {
                notice.setText("The simulated thread refused the report. It was not accepted.");
            } else {
                unconfirmed();
            }
            return true;
        }
        settle();
        notice.setText(
                delivery.confirm(
                        "Simulated receipt · Development\n"
                                + "Request "
                                + request.id.substring(0, 8)
                                + (data.getBoolean("duplicate")
                                        ? " · Original receipt found\n"
                                        : " · Received once\n")
                                + diagnosis
                                + "\nTest diagnosis from a second process in this app. "
                                + "Nothing left this phone or was saved."));
        offerRetry();
        return true;
    }

    private void timeOut() {
        boolean neverSent = awaitingService && !delivery.attempted();
        settle();
        if (neverSent) {
            notice.setText("The simulated thread did not start. Nothing sent.");
            offerRetry();
        } else {
            unconfirmed();
        }
    }

    private void unconfirmed() {
        notice.setText(delivery.unavailable());
        offerRetry();
    }

    private void refuse() {
        settle();
        if (delivery.attempted()) {
            notice.setText(delivery.unavailable());
        } else {
            notice.setText("The screen lost focus or approval is no longer valid. Nothing sent.");
        }
    }

    /** Ends the attempt, so a late connection or reply has no effect. */
    private void settle() {
        awaitingReply = false;
        awaitingService = false;
        handler.removeCallbacks(timeout);
        close.setText("Close");
    }

    private void offerRetry() {
        retry.setText(delivery.attempted() ? "Check receipt" : "Try sending");
        retry.setVisibility(View.VISIBLE);
        retry.setEnabled(true);
    }

    private boolean visible() {
        return !isFinishing() && hasWindowFocus() && !DiagnosticService.locked(this);
    }

    private boolean sendable() {
        return visible()
                && request != null
                && request.current(
                        recipient.getText().toString(),
                        preview.getText().toString(),
                        SystemClock.elapsedRealtime());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        // An overlay can hide the payload without covering the approval button.
        if ((event.getFlags()
                        & (MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
                != 0) {
            cancel();
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onPause() {
        cancel();
        super.onPause();
    }

    /** Drops the approval before closing, so nothing pending can still be sent. */
    private void cancel() {
        handler.removeCallbacks(arm);
        if (report != null) report.cancel();
        request = null;
        awaitingReply = false;
        awaitingService = false;
        handler.removeCallbacks(timeout);
        if (bound) unbindService(this);
        bound = false;
        service = null;
        finish();
    }
}
