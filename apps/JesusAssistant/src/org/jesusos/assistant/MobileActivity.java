package org.jesusos.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Explicit callbacks from the signed client. No URL, session or arbitrary intent is accepted. */
public final class MobileActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Dialog history;
    private boolean promoting;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRecentsScreenshotEnabled(false);
        if (Build.VERSION.SDK_INT < 34
                || !MobileClient.PACKAGE.equals(getLaunchedFromPackage())
                || !MobileClient.trusted(this, getLaunchedFromUid())) {
            finish();
            return;
        }
        Intent intent = getIntent();
        String action = intent.getAction();
        if ("org.jesusos.assistant.HISTORY".equals(action)) {
            TextView loading = new TextView(this);
            loading.setText(R.string.quick_loading);
            loading.setGravity(Gravity.CENTER);
            setContentView(loading);
            request(null);
            return;
        }
        if ("org.jesusos.assistant.LOGIN".equals(action)) {
            startActivity(new Intent(this, ProviderLoginActivity.class));
        } else if ("org.jesusos.assistant.WEB".equals(action)) {
            if (intent.hasExtra("environmentId") || intent.hasExtra("threadId")) {
                String path =
                        ChatRoute.handoff(
                                intent.getStringExtra("environmentId"),
                                intent.getStringExtra("threadId"));
                if (!path.isEmpty()) T3Activity.web(this, path);
            } else T3Activity.web(this, null);
        }
        finish();
    }

    private void request(QuickChat promote) {
        if (!MobileClient.unlocked(this)) {
            finish();
            return;
        }
        promoting = promote != null;
        worker.execute(
                () -> {
                    List<QuickChat> result = QuickHistory.request(getApplicationContext(), promote);
                    runOnUiThread(() -> complete(result));
                });
    }

    private void complete(List<QuickChat> chats) {
        if (isFinishing() || isDestroyed()) return;
        if (!MobileClient.unlocked(this)) {
            finish();
            return;
        }
        if (chats == null || promoting) {
            Toast.makeText(
                            this,
                            chats == null ? R.string.quick_failed : R.string.quick_promoted,
                            Toast.LENGTH_LONG)
                    .show();
            finish();
            return;
        }
        history =
                QuickHistory.show(
                        this,
                        chats,
                        chat -> {
                            String path = ChatRoute.handoff(chat.environmentId, chat.threadId);
                            if (!path.isEmpty()
                                    && MobileClient.unlocked(this)
                                    && !MobileClient.open(this, path)) T3Activity.web(this, path);
                            finish();
                        },
                        this::request);
        history.setOnDismissListener(
                dialog -> {
                    if (!promoting) finish();
                });
    }

    @Override
    protected void onPause() {
        if (history != null) history.dismiss();
        finish();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
