package org.jesusos.phoneagent;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CompletableFuture;

/**
 * Opens a screen and knows whether it did. Android drops a start from the background without an
 * error, so this empty Activity has to come to the front first and opens the screen from there.
 */
public final class ForegroundStart extends Activity {
    static final long LIMIT_MS = 5000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Request waiting; // Main thread.

    private static final class Request {
        final Intent target;
        final CompletableFuture<Boolean> opened = new CompletableFuture<>();

        Request(Intent target) {
            this.target = target;
        }
    }

    /** False means nothing was shown and nothing will be. Completes on the main thread. */
    static CompletableFuture<Boolean> open(Context context, Intent target) {
        Request mine = new Request(target);
        main.post(
                () -> {
                    // Phone Use would take the new screen for a part of its own task.
                    if (waiting != null || AgentService.running() || locked(context)) {
                        mine.opened.complete(false);
                        return;
                    }
                    waiting = mine;
                    main.postDelayed(() -> settle(mine, false), LIMIT_MS);
                    try {
                        context.startActivity(
                                new Intent(context, ForegroundStart.class)
                                        .addFlags(
                                                Intent.FLAG_ACTIVITY_NEW_TASK
                                                        | Intent.FLAG_ACTIVITY_NO_ANIMATION
                                                        | Intent
                                                                .FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
                    } catch (RuntimeException refused) {
                        settle(mine, false);
                    }
                });
        return mine.opened;
    }

    static boolean locked(Context context) {
        return context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private static void settle(Request mine, boolean opened) {
        if (waiting == mine) waiting = null;
        mine.opened.complete(opened);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Request mine = waiting; // Null if it was too late.
        if (mine != null) {
            boolean opened = false;
            try {
                if (!locked(this) && !AgentService.running()) {
                    startActivity(mine.target);
                    opened = true;
                }
            } catch (RuntimeException refused) {
                // No such screen, or it is not for us.
            }
            settle(mine, opened);
        }
        finish();
    }
}
