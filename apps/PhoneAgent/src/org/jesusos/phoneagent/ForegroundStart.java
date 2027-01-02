package org.jesusos.phoneagent;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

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
        final BooleanSupplier still;
        final CompletableFuture<Boolean> opened = new CompletableFuture<>();

        Request(Intent target, BooleanSupplier still) {
            this.target = target;
            this.still = still;
        }
    }

    /**
     * False means nothing was shown and nothing will be. {@code still} is asked last, right before
     * the screen opens. Completes on the main thread.
     */
    static CompletableFuture<Boolean> open(
            Context context, Intent target, BooleanSupplier still) {
        Request mine = new Request(target, still);
        main.post(() -> begin(context, mine));
        return mine.opened;
    }

    private static void begin(Context context, Request mine) {
        if (waiting != null) {
            // Android's confirmation must not fail because an app is just opening.
            waiting.opened.thenRun(() -> begin(context, mine));
            return;
        }
        // Phone Use would take the new screen for a part of its own task.
        if (AgentService.running() || locked(context)) {
            mine.opened.complete(false);
            return;
        }
        waiting = mine;
        main.postDelayed(() -> settle(mine, false), LIMIT_MS);
        // Android's confirmation can still be open in the task of an earlier start. Without a new
        // task Android would only bring that one back, and onResume would never run here.
        int flags =
                Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
        try {
            context.startActivity(new Intent(context, ForegroundStart.class).addFlags(flags));
        } catch (RuntimeException refused) {
            settle(mine, false);
        }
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
                if (!locked(this) && !AgentService.running() && mine.still.getAsBoolean()) {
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
