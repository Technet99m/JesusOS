package org.jesusos.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * The one question that waits for the user, and the "Ask me before" rules. The assistant shows it on
 * the card of the chat. If it can't, Phone Use asks on its own bar. Main thread, unless noted.
 */
final class Asks {
    static final String ACCEPT = "accept", DECLINE = "decline", EDIT = "edit";

    /** Nobody answered, or the task ended. */
    static final String NONE = "none";

    private static final Map<String, Boolean> RULES =
            Map.of(AskFirst.MESSAGE, true, AskFirst.CALENDAR, true, AskFirst.SETTINGS, false);
    private static final Uri ACTIVE = Uri.parse("content://org.jesusos.phoneagent.tasks/active");
    private static final long LIMIT_MS = 240_000, CLAIM_MS = 1500;
    // The runtime waits for a system setting in one call, so this has to end first.
    private static final long SETTING_MS = 38_000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Waiting open;

    private static final class Waiting {
        final String id = UUID.randomUUID().toString();
        final Context context;
        final AskFirst.Ask ask;
        final boolean editable;
        final String call;
        final BiConsumer<String, String> receive;
        boolean claimed;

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

    // Rules. Any thread.

    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("ask_first", Context.MODE_PRIVATE);
    }

    static Set<String> rules(Context context) {
        Set<String> on = new LinkedHashSet<>();
        for (Map.Entry<String, Boolean> rule : RULES.entrySet())
            if (saved(context).getBoolean(rule.getKey(), rule.getValue())) on.add(rule.getKey());
        return on;
    }

    static void rules(Context context, Bundle reply) {
        Set<String> on = rules(context);
        for (String rule : RULES.keySet()) reply.putBoolean(rule, on.contains(rule));
    }

    static boolean setRule(Context context, String rule, Bundle value) {
        if (!RULES.containsKey(rule) || value == null || !(value.get("on") instanceof Boolean))
            return false;
        return saved(context).edit().putBoolean(rule, value.getBoolean("on")).commit();
    }

    static AskFirst.App app(Context context, String name, String label) {
        Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
        Intent mail = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
        Intent event =
                new Intent(Intent.ACTION_INSERT).setDataAndType(null, "vnd.android.cursor.dir/event");
        Intent events =
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR);
        Intent insert = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI);
        return new AskFirst.App(
                name,
                label == null ? name : label,
                handles(context, name, sms) || handles(context, name, mail),
                handles(context, name, event)
                        || handles(context, name, events)
                        || handles(context, name, insert),
                ThemeScope.PACKAGE.equals(name));
    }

    private static boolean handles(Context context, String app, Intent intent) {
        return !context.getPackageManager()
                .queryIntentActivities(intent.setPackage(app), 0)
                .isEmpty();
    }

    // The question

    /**
     * Asks the user. {@code receive} gets one of the answers above, once, and the new text with
     * {@link #EDIT}. {@code call} names the tool call whose task needs it. It is
     * empty if nobody knows, and null for a phone setting, which has no task. Returns
     * false if another question is open.
     */
    static boolean open(
            Context context,
            AskFirst.Ask ask,
            boolean editable,
            String call,
            BiConsumer<String, String> receive) {
        if (open != null) return false;
        Waiting mine = new Waiting(context, ask, editable && !ask.cut, call, receive);
        open = mine;
        main.postDelayed(() -> finish(mine, NONE, ""), LIMIT_MS);
        main.postDelayed(
                () -> {
                    if (open != mine || mine.claimed) return;
                    if (!AgentService.showAsk(ask, how -> finish(mine, how, "")))
                        finish(mine, NONE, "");
                },
                CLAIM_MS);
        changed(context);
        return true;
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

    /** The assistant shows this question now, so the bar doesn't have to. */
    static String claim(String id) {
        if (open == null || !open.id.equals(id)) return "stale";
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
     * For media volume and brightness, which need no screen. Call from a worker. Returns null if it
     * may change, or an error code.
     */
    static String setting(Context context, String name, int from, int to, int max) {
        if (!rules(context).contains(AskFirst.SETTINGS)) return null;
        String label = name.equals("brightness") ? "Brightness" : "Media volume";
        AskFirst.Ask ask =
                new AskFirst.Ask(
                        AskFirst.SETTINGS,
                        "",
                        label + ": " + from + " → " + to + " of " + max,
                        "",
                        label,
                        -1,
                        false);
        CompletableFuture<String> answer = new CompletableFuture<>();
        Object[] mine = new Object[1];
        main.post(
                () -> {
                    if (!open(context, ask, false, null, (how, text) -> answer.complete(how)))
                        answer.complete(NONE);
                    else mine[0] = open;
                });
        String how = NONE;
        try {
            how = answer.get(SETTING_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception late) {
            // A late answer must not change anything, so the question goes away.
            main.post(
                    () -> {
                        if (open != null && open == mine[0]) drop();
                    });
        }
        return how.equals(ACCEPT) ? null : how.equals(DECLINE) ? "refused" : "unanswered";
    }
}
