package org.jesusos.assistant;

import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells the live reply when Phone Use controls the screen, so that nothing covers the app it works
 * in or its Stop bar. Phone Use signals each start and end. The poll only covers a missed signal.
 */
final class PhoneUseWatch {
    interface Listener {
        /** {@code call} names the tool call whose task began or ended, or is empty. */
        void onPhoneUse(boolean active, String ended, String call);

        /** Phone Use began or ended to wait for the user's OK. See {@link #ask}. */
        void onPhoneAsk();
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
    private LiveAsk ask;
    private String askCall;

    /** The answer that Phone Use hasn't taken yet. What was read before that is out of date. */
    private LiveAsk answering;

    PhoneUseWatch(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean active() {
        return active;
    }

    /** What Phone Use wants to do and only the user can allow, or null. */
    LiveAsk ask() {
        return ask;
    }

    /** The call whose task waits for {@link #ask}. Empty if unknown, null for a phone setting. */
    String askCall() {
        return askCall;
    }

    /** The user can see the question here, so Phone Use doesn't show its own. */
    void showing(LiveAsk ask) {
        reader.execute(() -> call("askShown", ask.id, null));
    }

    /**
     * {@code how} is accept, decline, or edit with the new text. Phone Use checks it again, and
     * {@code refused} runs if it didn't take the answer.
     */
    void answer(LiveAsk shown, String how, String text, Runnable refused) {
        ask = null;
        answering = shown;
        Bundle args = new Bundle();
        args.putString("answer", how);
        args.putString("seen", shown.seen);
        if (how.equals("edit")) args.putString("text", text);
        reader.execute(
                () -> {
                    Bundle reply = call("answerAsk", shown.id, args);
                    boolean took = reply != null && "answered".equals(reply.getString("state"));
                    main.post(
                            () -> {
                                if (answering == shown) answering = null;
                                if (!took) refused.run();
                                read();
                            });
                });
    }

    private static LiveAsk ask(Bundle reply) {
        Bundle open = reply == null ? null : reply.getBundle("ask");
        if (open == null) return null;
        String text = open.getString("text", ""), app = open.getString("app", "");
        boolean cut = open.getBoolean("cut");
        return new LiveAsk(
                open.getString("id", ""),
                open.getString("seen", ""),
                open.getString("kind", ""),
                open.getString("title", ""),
                text,
                app.isEmpty() ? List.of() : List.of(app),
                List.of(),
                !cut,
                true,
                false,
                cut,
                open.getBoolean("editable"),
                "decline");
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
            ask = answering = null;
        }
    }

    /** The card now shows how the task ended, so Phone Use can close its own finished bar. */
    void shown() {
        String id = resultId;
        resultId = "";
        if (id.isEmpty()) return;
        reader.execute(() -> call("shown", id, null));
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
                    Bundle reply = call("overview", null, null);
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
        LiveAsk before = ask;
        // A phone setting needs no Phone Use task, so this can come without one.
        ask = ask(reply);
        if (ask != null && ask.same(answering)) ask = null;
        askCall = ask == null ? null : reply.getBundle("ask").getString("call");
        if (changed)
            listener.onPhoneUse(
                    now,
                    reply == null ? "" : reply.getString("ended", ""),
                    reply == null ? "" : reply.getString("call", ""));
        if (ask == null ? before != null : !ask.same(before)) listener.onPhoneAsk();
        if (again) {
            again = false;
            read();
        } else if (watching) {
            main.postDelayed(poll, POLL_MS);
        }
    }

    private Bundle call(String method, String arg, Bundle extras) {
        if (!AgentProvider.trusted(app)) return null;
        try {
            return app.getContentResolver().call(TASKS, method, arg, extras);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
