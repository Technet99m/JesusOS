package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.CalendarContract;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * The one question that waits for the user. The assistant shows it on the card of the chat. If it
 * can't, Phone Use asks on its own bar. Nothing but a tap there is an answer: the runtime, the model
 * and every command it can run only learn the outcome. Main thread, unless noted.
 */
final class Asks {
    static final String ACCEPT = "accept", DECLINE = "decline", EDIT = "edit";

    /** Nobody answered, or the task ended. */
    static final String NONE = "none";

    /** Neither a card nor the bar could show it. */
    private static final String HIDDEN = "hidden";

    private static final Uri ACTIVE = Uri.parse("content://org.jesusos.phoneagent.tasks/active");
    private static final long LIMIT_MS = 240_000, CLAIM_MS = 1500, HIDDEN_MS = 12_000;
    private static final long CHECK_MS = 250;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Waiting open;

    private static final class Waiting {
        // Two requests for the same thing are still two questions. An answer names one of them.
        final String id = UUID.randomUUID().toString();
        final Context context;
        final AskFirst.Ask ask;
        final boolean editable;
        final String call;
        final BiConsumer<String, String> receive;
        boolean claimed, barred;

        Waiting(
                Context context,
                AskFirst.Ask ask,
                boolean editable,
                String call,
                BiConsumer<String, String> receive) {
            this.call = call;
            this.context = context;
            this.ask = ask;
            this.editable = editable;
            this.receive = receive;
        }
    }

    private Asks() {}

    static AskFirst.App app(Context context, String name, String label) {
        Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
        Intent mail = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
        Intent event =
                new Intent(Intent.ACTION_INSERT).setDataAndType(null, "vnd.android.cursor.dir/event");
        Intent events =
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR);
        Intent insert = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI);
        Intent store = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + name));
        return new AskFirst.App(
                name,
                label == null ? name : label,
                handles(context, name, sms) || handles(context, name, mail),
                handles(context, name, event)
                        || handles(context, name, events)
                        || handles(context, name, insert),
                ThemeScope.PACKAGE.equals(name),
                handles(context, name, store),
                AskFirst.reads(
                        context.getResources().getConfiguration().getLocales().get(0).getLanguage()));
    }

    private static boolean handles(Context context, String app, Intent intent) {
        return !context.getPackageManager()
                .queryIntentActivities(intent.setPackage(app), 0)
                .isEmpty();
    }

    /** Whether the owner can see a question and is the one who answers it. Any thread. */
    private static boolean present(Context context) {
        try {
            UserManager users = context.getSystemService(UserManager.class);
            return users.isSystemUser()
                    && users.isUserForeground()
                    && users.isUserUnlocked()
                    && context.getSystemService(PowerManager.class).isInteractive()
                    && !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
        } catch (RuntimeException unknown) {
            return false;
        }
    }

    /**
     * Asks the user. {@code receive} gets one of the answers above, once, and the new text with
     * {@link #EDIT}. Anything but those three means no. {@code call} names the tool call that needs
     * it, and is empty if nobody knows. Then no chat shows the question. Returns false if another
     * question is open.
     */
    static boolean open(
            Context context,
            AskFirst.Ask ask,
            boolean editable,
            String call,
            BiConsumer<String, String> receive) {
        return put(new Waiting(context, ask, editable && !ask.cut, call, receive), LIMIT_MS);
    }

    private static boolean put(Waiting mine, long limit) {
        if (open != null) return false;
        open = mine;
        main.postDelayed(() -> finish(mine, NONE, ""), limit);
        main.postDelayed(() -> fallback(mine), CLAIM_MS);
        // Without the bar the card gets more time. T3 may still have to name the call to it.
        main.postDelayed(
                () -> {
                    if (open == mine && !mine.claimed && !mine.barred) finish(mine, HIDDEN, "");
                },
                HIDDEN_MS);
        changed(mine.context);
        return true;
    }

    private static void fallback(Waiting mine) {
        if (open == mine && !mine.claimed)
            mine.barred = AgentService.showAsk(mine.ask, how -> tapped(mine, how));
    }

    /** The bar can't ask any longer. A question that is on a card stays. */
    static void barGone() {
        if (open != null && open.barred && !open.claimed) finish(open, HIDDEN, "");
    }

    static boolean waiting() {
        return open != null;
    }

    /** The task ended, so nothing waits for an answer any more. */
    static void drop() {
        Waiting old = open;
        open = null;
        if (old == null) return;
        AgentService.hideAsk();
        changed(old.context);
    }

    private static void finish(Waiting mine, String how, String text) {
        if (open != mine) return;
        open = null;
        AgentService.hideAsk();
        changed(mine.context);
        mine.receive.accept(how, text);
    }

    /** A button on the bar. */
    private static void tapped(Waiting mine, String how) {
        boolean takes = how.equals(DECLINE) || !mine.ask.cut && present(mine.context);
        finish(mine, takes ? how : NONE, "");
    }

    /** The assistant shows this question now, so the bar doesn't have to. */
    static String claim(String id) {
        if (open == null || !open.id.equals(id)) return "stale";
        if (!present(open.context)) return "locked";
        open.claimed = true;
        AgentService.hideAsk();
        return "shown";
    }

    /** Takes an answer only to the question and the content the user has seen. */
    static String answer(String id, Bundle extras) {
        if (open == null || extras == null || !open.id.equals(id)) return "stale";
        if (!open.ask.seen.equals(extras.getString("seen"))) return "stale";
        String how = extras.getString("answer", ""), text = extras.getString("text", "");
        switch (how) {
            case ACCEPT:
                if (open.ask.cut) return "invalid";
                break;
            case EDIT:
                if (!open.editable || text.isBlank() || !Fields.input(text)) return "invalid";
                break;
            case DECLINE:
                break;
            default:
                return "invalid";
        }
        if (!how.equals(DECLINE) && !present(open.context)) return "locked";
        finish(open, how, text);
        return "answered";
    }

    static void describe(Bundle reply) {
        if (open == null) return;
        Bundle out = new Bundle();
        out.putString("id", open.id);
        out.putString("seen", open.ask.seen);
        out.putString("kind", open.ask.kind);
        out.putString("title", open.ask.title);
        out.putString("text", open.ask.text);
        out.putString("app", open.ask.app);
        out.putBoolean("cut", open.ask.cut);
        out.putBoolean("editable", open.editable);
        out.putString("call", open.call);
        reply.putBundle("ask", out);
    }

    static void changed(Context context) {
        try {
            context.getContentResolver().notifyChange(ACTIVE, null);
        } catch (RuntimeException unavailable) {
            // Failure of an observer must never suppress Stop or prevent cleanup.
        }
    }

    /**
     * Asks for one action that Phone Use doesn't do itself, and waits. Call from a worker. Null
     * means that the user has just allowed exactly this, for now and once. The caller checks its
     * target again before it acts. Otherwise the reason: refused, unanswered, busy, locked, or hidden
     * if nothing could show the question.
     *
     * <p>{@code gone} tells that nobody waits for the outcome any more. An answer after that, or
     * after {@code waitMs}, allows nothing. No Phone Use task runs while this is open, because it
     * could tap the answer itself.
     */
    static String approve(
            Context context, AskFirst.Ask ask, String call, long waitMs, BooleanSupplier gone) {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException();
        if (ask == null || call == null || ask.cut || gone.getAsBoolean()) return "unanswered";
        long until = SystemClock.elapsedRealtime() + Math.min(waitMs, LIMIT_MS);
        CompletableFuture<String> answer = new CompletableFuture<>();
        Waiting mine =
                new Waiting(context, ask, false, call, (how, text) -> answer.complete(how));
        main.post(
                () -> {
                    if (!present(context)) answer.complete("locked");
                    else if (AgentService.running()
                            || !put(mine, until - SystemClock.elapsedRealtime()))
                        answer.complete("busy");
                });
        String how = null;
        try {
            while (how == null) {
                try {
                    how = answer.get(CHECK_MS, TimeUnit.MILLISECONDS);
                } catch (TimeoutException waiting) {
                    if (gone.getAsBoolean() || SystemClock.elapsedRealtime() >= until) how = NONE;
                    else if (!present(context)) how = "locked";
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            how = NONE;
        } catch (ExecutionException | RuntimeException failed) {
            how = NONE;
        }
        // Also if it hasn't come up yet. A tap from now on finds nothing to answer.
        main.post(
                () -> {
                    if (open == mine) drop();
                });
        switch (how) {
            case ACCEPT:
                if (gone.getAsBoolean() || SystemClock.elapsedRealtime() >= until)
                    return "unanswered";
                return present(context) ? null : "locked";
            case DECLINE:
                return "refused";
            case "busy":
            case "locked":
            case HIDDEN:
                return how;
            default:
                return "unanswered";
        }
    }
}
