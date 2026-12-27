package org.jesusos.assistant;

import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells the live reply when Phone Use controls the screen, so that nothing covers the app it works
 * in or its Stop bar. Phone Use signals each start and end. The poll only covers a missed signal.
 */
final class PhoneUseWatch {
    interface Listener {
        void onPhoneUse(boolean active, String ended);
    }

    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks/active");
    private static final long POLL_MS = 1000;

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::read;
    private final ContentObserver observer =
            new ContentObserver(main) {
                @Override
                public void onChange(boolean self) {
                    read();
                }
            };
    private boolean watching, active, reading, again;
    private String resultId = "";

    PhoneUseWatch(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean active() {
        return active;
    }

    void watch(boolean on) {
        if (watching == on) return;
        watching = on;
        if (on) {
            try {
                app.getContentResolver().registerContentObserver(TASKS, true, observer);
            } catch (RuntimeException absent) {
                // Phone Use isn't part of this image. The poll reports it as inactive.
            }
            read();
        } else {
            app.getContentResolver().unregisterContentObserver(observer);
            main.removeCallbacks(poll);
            active = false;
        }
    }

    /** The card now shows how the task ended, so Phone Use can close its own finished bar. */
    void shown() {
        String id = resultId;
        resultId = "";
        if (id.isEmpty()) return;
        reader.execute(() -> call("shown", id));
    }

    private void read() {
        main.removeCallbacks(poll);
        if (!watching) return;
        if (reading) {
            again = true;
            return;
        }
        reading = true;
        reader.execute(
                () -> {
                    Bundle reply = call("overview", null);
                    main.post(() -> took(reply));
                });
    }

    private void took(Bundle reply) {
        reading = false;
        if (!watching) return;
        boolean now =
                reply != null
                        && (reply.getBoolean("active")
                                || "running".equals(reply.getString("state")));
        boolean changed = now != active;
        active = now;
        if (changed && !now) resultId = reply == null ? "" : reply.getString("resultId", "");
        if (changed) listener.onPhoneUse(now, reply == null ? "" : reply.getString("ended", ""));
        if (again) {
            again = false;
            read();
        } else if (watching) {
            main.postDelayed(poll, POLL_MS);
        }
    }

    private Bundle call(String method, String arg) {
        if (!AgentProvider.trusted(app)) return null;
        try {
            return app.getContentResolver().call(TASKS, method, arg, null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
