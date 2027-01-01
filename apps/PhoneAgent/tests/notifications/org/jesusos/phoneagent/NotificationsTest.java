package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.Notification.Action;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Parcelable;
import android.os.SystemClock;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs the real listener and actions behind the real broker, with fakes for Android. */
public final class NotificationsTest {
    private static final String CHAT = "com.chat", BANK = "com.bank", NEWS = "com.news";
    private static final int UID = 10123;
    private static final BooleanSupplier WAITING = () -> false;
    private static long clock;
    private static NotificationAccess listener;
    private static ActionBroker broker;

    /** What the user answers, and what happens while the question is open. */
    private static String answer;

    private static Runnable meanwhile;
    private static AskFirst.Ask asked;

    public static void main(String[] args) throws Exception {
        consent();
        locked();
        reading();
        filtered();
        redacted();
        malformed();
        history();
        bounds();
        waiting();
        revoked();
        replies();
        refused();
        stale();
        unusable();
        shortened();
        shared();
        groups();
        failures();
        System.out.println("Notification checks passed");
    }

    private static void consent() throws Exception {
        reset();
        post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        NotificationManager.granted = null;
        JSONObject reply = ask("notifications.list", "{}");
        same("needs_consent", reply.get("error"));
        same(
                "notification_access",
                reply.getJSONArray("consents").getJSONObject(0).get("consent"));
        error("needs_consent", "notifications.history", "{}");
        error("needs_consent", "notifications.reply", "{\"id\":\"x\",\"text\":\"y\"}");
        // Access for another component of this app isn't enough.
        NotificationManager.granted = String.class;
        error("needs_consent", "notifications.list", "{}");
        // Allowed, but Android hasn't connected the listener yet.
        NotificationManager.granted = NotificationAccess.class;
        listener.onDestroy();
        error("unavailable", "notifications.list", "{}");
        listener = new NotificationAccess();
        listener.onListenerConnected();
        NotificationListenerService.bound = false;
        error("unavailable", "notifications.list", "{}");
    }

    private static void locked() throws Exception {
        reset();
        String id = post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        KeyguardManager.locked = true;
        error("locked", "notifications.list", "{}");
        error("locked", "notifications.history", "{}");
        error("locked", "notifications.reply", reply(id, "Yes"));
        KeyguardManager.locked = false;
        UserManager.foreground = false;
        error("locked", "notifications.list", "{}");
        UserManager.foreground = true;
        UserManager.unlocked = false;
        error("locked", "notifications.list", "{}");
        UserManager.unlocked = true;

        // Locked while the user looked at the question. The broker checks it, and so does the
        // action itself.
        PendingIntent intent = intent(CHAT);
        id = post(chat("a", "Anna", "Dinner?", intent));
        meanwhile = () -> KeyguardManager.locked = true;
        error("locked", "notifications.reply", reply(id, "Yes"));
        same(0, intent.sent.size());
        KeyguardManager.locked = false;
        meanwhile = () -> {};
        Plan plan = actions().get("notifications.reply").plan(new JSONObject(reply(id, "Yes")));
        KeyguardManager.locked = true;
        refused("locked", plan);
        same(0, intent.sent.size());
    }

    private static void reading() throws Exception {
        reset();
        post(plain("old", NEWS, "Rain  today\n", "Take\u202e an umbrella"));
        Notification group = new Notification();
        group.category = "msg";
        group.extras
                .with(Notification.EXTRA_CONVERSATION_TITLE, "Family")
                .with(Notification.EXTRA_TITLE, "Family: Anna")
                .with(Notification.EXTRA_SUB_TEXT, "+1 555")
                .with(Notification.EXTRA_TEXT, "See you")
                .with(
                        Notification.EXTRA_MESSAGES,
                        new Parcelable[] {
                            new Notification.MessagingStyle.Message("Hi", 1000, "Anna"),
                            new Notification.MessagingStyle.Message("Hello", 2000, (Person) null),
                            new Notification.MessagingStyle.Message(null, 3000, "Bob")
                        });
        group.actions = new Action[] {replyAction(intent(CHAT))};
        post(new StatusBarNotification("g", CHAT, UID, 0, ++clock, group));

        JSONArray all = ok("notifications.list", "{}").getJSONArray("notifications");
        same(2, all.length());
        JSONObject first = all.getJSONObject(0), second = all.getJSONObject(1);
        same("Chat", first.get("label"));
        same("Family", first.get("title"));
        same("+1 555", first.get("detail"));
        same("msg", first.get("category"));
        same(false, first.has("text"));
        JSONArray messages = first.getJSONArray("messages");
        same("Anna", messages.getJSONObject(0).get("from"));
        same(true, messages.getJSONObject(1).get("outgoing"));
        same("[attachment]", messages.getJSONObject(2).get("text"));
        same(36, first.getString("reply_id").length());
        same("Rain today", second.get("title"));
        same("Take an umbrella", second.get("text"));
        same(false, second.has("reply_id"));

        all = ok("notifications.list", "{\"app\":\"com.news\"}").getJSONArray("notifications");
        same(1, all.length());
        JSONObject one = ok("notifications.list", "{\"limit\":1}");
        same(1, one.getJSONArray("notifications").length());
        same(1, one.get("omitted"));
        for (String bad :
                new String[] {
                    "{\"limit\":0}", "{\"limit\":101}", "{\"limit\":\"5\"}", "{\"app\":7}",
                    "{\"app\":\"a b\"}", "{\"all\":true}", "{\"app\":null}"
                }) error("invalid", "notifications.list", bad);

        // Gone from the screen, whether or not Android told the listener.
        NotificationListenerService.showing.clear();
        same(0, ok("notifications.list", "{}").getJSONArray("notifications").length());
        JSONArray past = ok("notifications.history", "{}").getJSONArray("notifications");
        same(true, past.getJSONObject(1).get("removed"));
        same(false, past.getJSONObject(1).has("reply_id"));
    }

    private static void filtered() throws Exception {
        reset();
        post(plain("self", "org.jesusos.phoneagent", "x", "x"));
        post(plain("card", "org.jesusos.assistant", "x", "x"));
        post(plain("t3", "org.jesusos.mobile", "x", "x"));
        // A work profile, and a notification for all users.
        post(new StatusBarNotification("w", CHAT, 1010123, 10, ++clock, text("Work", "x")));
        post(new StatusBarNotification("all", CHAT, UID, -1, ++clock, text("All", "x")));
        same(0, ok("notifications.list", "{}").getJSONArray("notifications").length());
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());

        // Turning an app off for Phone Use also removes what was already kept.
        post(plain("n", NEWS, "News", "x"));
        post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        same(2, ok("notifications.history", "{}").getJSONArray("notifications").length());
        exclude(CHAT, true);
        same(1, ok("notifications.list", "{}").getJSONArray("notifications").length());
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());
        exclude(CHAT, false);
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());

        // Also when nothing was read while it was off.
        reset();
        post(plain("n", NEWS, "News", "x"));
        String id = post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        exclude(CHAT, true);
        exclude(CHAT, false);
        JSONArray kept = ok("notifications.history", "{}").getJSONArray("notifications");
        same(1, kept.length());
        same("News", kept.getJSONObject(0).get("title"));
        error("stale", "notifications.reply", reply(id, "Yes"));
        // It is still on the screen, so it can be listed. That doesn't make it history again.
        same(2, ok("notifications.list", "{}").getJSONArray("notifications").length());
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());
        post(chat("a", "Anna", "Dinner?", intent(CHAT)));
        kept = ok("notifications.history", "{}").getJSONArray("notifications");
        same(2, kept.length());
        same(false, kept.toString().contains("Lunch"));

        // A group summary only repeats its group.
        reset();
        StatusBarNotification summary = plain("s", CHAT, "2 chats", "x");
        summary.getNotification().flags = Notification.FLAG_GROUP_SUMMARY;
        summary.group = "chats";
        post(summary);
        same(1, ok("notifications.list", "{}").getJSONArray("notifications").length());
        StatusBarNotification child = chat("a", "Anna", "Lunch?", intent(CHAT));
        child.group = "chats";
        post(child);
        JSONArray all = ok("notifications.list", "{}").getJSONArray("notifications");
        same(1, all.length());
        same("Anna", all.getJSONObject(0).get("title"));
    }

    private static void redacted() throws Exception {
        reset();
        StatusBarNotification secret = chat("s", "Bank", "Balance 12.50", intent(CHAT));
        secret.getNotification().visibility = Notification.VISIBILITY_SECRET;
        post(secret);
        post(chat("c", "Service", "Your verification code is 493 021", intent(CHAT)));
        String all = ok("notifications.list", "{}").toString();
        for (String hidden : new String[] {"12.50", "493", "verification", "Service", "reply_id"})
            same(false, all.contains(hidden));
        same(
                true,
                new JSONObject(all)
                        .getJSONArray("notifications")
                        .getJSONObject(0)
                        .get("redacted"));
        // Also when the code comes as its own message.
        StatusBarNotification split = chat("c", "Anna", "x", intent(CHAT));
        split.getNotification()
                .extras
                .with(
                        Notification.EXTRA_MESSAGES,
                        new Parcelable[] {
                            new Notification.MessagingStyle.Message("The PIN is", 1, "Anna"),
                            new Notification.MessagingStyle.Message("4821", 2, "Anna")
                        });
        post(split);
        same(false, ok("notifications.list", "{}").toString().contains("4821"));
        // Neither half alone is a code.
        post(chat("c", "Service", "Order 493021 shipped", intent(CHAT)));
        post(chat("s", "Anna", "What is the door access code?", intent(CHAT)));
        all = ok("notifications.list", "{}").toString();
        same(true, all.contains("493021") && all.contains("door access"));
    }

    private static void malformed() throws Exception {
        reset();
        StatusBarNotification bad = plain("bad", NEWS, "x", "x");
        bad.getNotification().extras.malformed = true;
        post(bad);
        listener.onNotificationPosted(null);
        listener.onNotificationRemoved(null, null, NotificationListenerService.REASON_CANCEL);
        post(plain("n", NEWS, "News", "x"));
        same(1, ok("notifications.list", "{}").getJSONArray("notifications").length());
    }

    private static void history() throws Exception {
        reset();
        // It was there before the user gave access: shown now, but not history.
        NotificationListenerService.showing.put("old", plain("old", NEWS, "Before", "x"));
        listener.onListenerConnected();
        same(1, ok("notifications.list", "{}").getJSONArray("notifications").length());
        JSONObject empty = ok("notifications.history", "{}");
        same(0, empty.getJSONArray("notifications").length());
        String cursor = empty.getString("cursor");

        // An update that still has the earlier messages replaces them.
        Notification.MessagingStyle.Message hi =
                new Notification.MessagingStyle.Message("Hi", 1000, "Anna");
        Notification.MessagingStyle.Message more =
                new Notification.MessagingStyle.Message("There?", 2000, "Anna");
        PendingIntent intent = intent(CHAT);
        for (Parcelable[] messages : new Parcelable[][] {{hi}, {hi, more}, {hi, more}}) {
            StatusBarNotification chat = chat("a", "Anna", "x", intent);
            chat.getNotification().extras.with(Notification.EXTRA_MESSAGES, messages);
            post(chat);
        }
        for (int i = 1; i <= 3; i++) post(plain("n", NEWS, "News " + i, "x"));
        StatusBarNotification music = plain("m", NEWS, "Song", "x");
        music.getNotification().flags = Notification.FLAG_ONGOING_EVENT;
        post(music);
        JSONObject page = ok("notifications.history", "{}");
        JSONArray all = page.getJSONArray("notifications");
        same(4, all.length());
        same(2, all.getJSONObject(0).getJSONArray("messages").length());
        same("News 1", all.getJSONObject(1).get("title"));
        same(true, all.getJSONObject(1).get("removed"));
        same(false, all.getJSONObject(3).has("removed"));
        same(false, page.get("more"));

        // The newest first choice without a cursor, and every page in turn with one.
        page = ok("notifications.history", "{\"limit\":2}");
        same("News 2", page.getJSONArray("notifications").getJSONObject(0).get("title"));
        same(true, page.get("more"));
        int read = 0;
        for (String after = cursor; ; after = page.getString("cursor")) {
            page = ok("notifications.history", "{\"limit\":3,\"after\":\"" + after + "\"}");
            read += page.getJSONArray("notifications").length();
            if (!page.getBoolean("more")) break;
        }
        same(4, read);
        page = ok("notifications.history", "{\"after\":\"" + page.getString("cursor") + "\"}");
        same(0, page.getJSONArray("notifications").length());
        page = ok("notifications.history", "{\"after\":\"start\",\"app\":\"com.news\"}");
        same(3, page.getJSONArray("notifications").length());
        // A cursor from before a restart reads everything again and says so.
        page = ok("notifications.history", "{\"after\":\"zzzzzzzz-9\"}".replace('z', '0'));
        same(true, page.get("restarted"));
        same(4, page.getJSONArray("notifications").length());
        for (String bad :
                new String[] {
                    "{\"after\":\"9\"}", "{\"after\":3}", "{\"wait\":1}",
                    "{\"after\":\"start\",\"wait\":9}"
                }) error("invalid", "notifications.history", bad);

        // A read can be faster than the event. That keeps the ID and still makes it history.
        reset();
        StatusBarNotification early = chat("a", "Anna", "Lunch?", intent);
        show(early);
        String id = onlyId(ok("notifications.list", "{}"));
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
        listener.onNotificationPosted(early);
        same(id, onlyId(ok("notifications.history", "{}")));
        // A new reply button for the same text is nothing new to read, but ends the old ID.
        cursor = ok("notifications.history", "{}").getString("cursor");
        String renewed = post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        same(false, id.equals(renewed));
        same(renewed, onlyId(ok("notifications.history", "{}")));
        page = ok("notifications.history", "{\"after\":\"" + cursor + "\"}");
        same(0, page.getJSONArray("notifications").length());

        // Entries age with the time since the phone started, which setting its clock can't change.
        reset();
        post(plain("n", NEWS, "News", "x"));
        SystemClock.elapsed += NotificationStore.KEEP_MS;
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());
        SystemClock.elapsed++;
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());

        // A new reply button for the same text doesn't keep it longer. New text starts again.
        reset();
        id = post(chat("a", "Anna", "Lunch?", intent));
        SystemClock.elapsed += NotificationStore.KEEP_MS;
        PendingIntent latest = intent(CHAT);
        renewed = post(chat("a", "Anna", "Lunch?", latest));
        same(false, id.equals(renewed));
        same(renewed, onlyId(ok("notifications.history", "{}")));
        SystemClock.elapsed++;
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
        latest = intent(CHAT);
        renewed = post(chat("a", "Anna", "Lunch?", latest));
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
        // It is still showing, so it can still be answered.
        ok("notifications.reply", reply(renewed, "x"));
        same(1, latest.sent.size());
        post(chat("a", "Anna", "Dinner?", latest));
        SystemClock.elapsed += NotificationStore.KEEP_MS;
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());

        // The same for anything else that only the reply or the app's own bookkeeping has.
        for (int i = 0; i < 3; i++) {
            reset();
            id = post(chat("a", "Anna", "Lunch?", intent));
            cursor = ok("notifications.history", "{}").getString("cursor");
            SystemClock.elapsed += NotificationStore.KEEP_MS;
            int change = i;
            meanwhile = () -> show(changed(change, 1, intent));
            int sent = intent.sent.size();
            error("stale", "notifications.reply", reply(id, "x"));
            same(true, asked != null);
            same(sent, intent.sent.size());
            renewed = post(changed(i, 1, intent));
            same(false, id.equals(renewed));
            same(renewed, onlyId(ok("notifications.history", "{}")));
            page = ok("notifications.history", "{\"after\":\"" + cursor + "\"}");
            same(0, page.getJSONArray("notifications").length());
            SystemClock.elapsed++;
            same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
            renewed = post(changed(i, 2, intent));
            same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
            meanwhile = () -> {};
            ok("notifications.reply", reply(renewed, "x"));
            StatusBarNotification fresh = changed(i, 2, intent);
            fresh.getNotification().extras.with(Notification.EXTRA_TEXT, "Dinner?");
            renewed = post(fresh);
            same(renewed, onlyId(ok("notifications.history", "{}")));
            page = ok("notifications.history", "{\"after\":\"" + cursor + "\"}");
            same("Dinner?", only(page).get("text"));
            SystemClock.elapsed += NotificationStore.KEEP_MS;
            same(renewed, onlyId(ok("notifications.history", "{}")));
        }

        reset();
        post(chat("a", "Anna", "Lunch?", intent));
        SystemClock.elapsed += NotificationStore.KEEP_MS;
        same(null, post(plain("a", CHAT, "Anna", "Lunch?")));
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());
        SystemClock.elapsed++;
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());

        // Lockdown and an app the user blocked.
        reset();
        post(chat("a", "Anna", "Lunch?", intent));
        post(plain("n", NEWS, "News", "x"));
        listener.onNotificationRemoved(
                NotificationListenerService.showing.get("n"),
                null,
                NotificationListenerService.REASON_PACKAGE_BANNED);
        same(1, ok("notifications.history", "{}").getJSONArray("notifications").length());
        listener.onNotificationRemoved(
                NotificationListenerService.showing.get("a"),
                null,
                NotificationListenerService.REASON_LOCKDOWN);
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
    }

    /** Anna's message with another reply field, button name or shortcut. */
    private static StatusBarNotification changed(int what, int version, PendingIntent intent) {
        StatusBarNotification posted = chat("a", "Anna", "Lunch?", intent);
        RemoteInput input = new RemoteInput(what == 0 ? "key" + version : "key", true);
        String name = what == 1 ? "Reply " + version : "Reply";
        Notification notification = posted.getNotification();
        Action action = new Action(name, intent, Action.SEMANTIC_ACTION_REPLY, input);
        if (what == 2) notification.shortcut = "private" + version;
        notification.actions = new Action[] {action};
        return posted;
    }

    private static void bounds() throws Exception {
        NotificationStore store = new NotificationStore();
        same(true, store.post(note("a", 0), null, true) == null); // Not started.
        store.begin(0);
        for (int i = 1; i <= 50; i++) store.post(note("noisy", i), null, true);
        same(NotificationStore.MAX_PER_KEY, store.read("start", n -> true, 500).entries.size());
        for (int i = 0; i < 300; i++) store.post(note("k" + i, 100), null, true);
        same(NotificationStore.MAX, store.read("start", n -> true, 500).entries.size());
        SystemClock.elapsed += NotificationStore.KEEP_MS;
        same(NotificationStore.MAX, store.read(null, n -> true, 500).entries.size());
        SystemClock.elapsed++;
        same(0, store.read(null, n -> true, 500).entries.size());

        // Long text in many notifications still fits in one reply, and the next page goes on.
        reset();
        for (int i = 0; i < 100; i++) post(plain("n" + i, NEWS, "T" + i, "й".repeat(3000)));
        JSONObject page = ok("notifications.history", "{\"after\":\"start\",\"limit\":100}");
        int first = page.getJSONArray("notifications").length();
        same(true, first > 10 && first < 100 && page.getBoolean("more"));
        page =
                ok(
                        "notifications.history",
                        "{\"limit\":1,\"after\":\"" + page.getString("cursor") + "\"}");
        same("T" + first, page.getJSONArray("notifications").getJSONObject(0).get("title"));
        JSONArray newest =
                ok("notifications.history", "{\"limit\":100}").getJSONArray("notifications");
        same("T99", newest.getJSONObject(newest.length() - 1).get("title"));
        JSONObject list = ok("notifications.list", "{\"limit\":100}");
        same(100, list.getJSONArray("notifications").length() + list.getInt("omitted"));
    }

    private static void waiting() throws Exception {
        reset();
        post(plain("n", NEWS, "Earlier", "x"));
        String cursor = ok("notifications.history", "{}").getString("cursor");
        String args = "{\"after\":\"" + cursor + "\",\"wait\":8,\"app\":\"com.chat\"}";
        CompletableFuture<JSONObject> event = later(args, WAITING);
        Thread.sleep(50);
        post(plain("n", NEWS, "Another app", "x"));
        JSONObject second = ask("notifications.history", args);
        same("busy", second.get("error"));
        same(false, event.isDone());
        post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        JSONArray found =
                event.get(5, TimeUnit.SECONDS)
                        .getJSONObject("result")
                        .getJSONArray("notifications");
        same(1, found.length());
        same("Anna", found.getJSONObject(0).get("title"));

        // Nothing new, and a caller that left.
        cursor = ok("notifications.history", "{}").getString("cursor");
        args = "{\"after\":\"" + cursor + "\",\"wait\":1}";
        same(0, ok("notifications.history", args).getJSONArray("notifications").length());
        boolean[] gone = {false};
        event = later(args.replace("1}", "8}"), () -> gone[0]);
        Thread.sleep(50);
        gone[0] = true;
        event.get(3, TimeUnit.SECONDS);

        // Locked or revoked during the wait: nothing that arrived is returned.
        event = later(args.replace("1}", "8}"), WAITING);
        Thread.sleep(50);
        KeyguardManager.locked = true;
        post(chat("a", "Anna", "Secret", intent(CHAT)));
        same("locked", event.get(5, TimeUnit.SECONDS).get("error"));
        KeyguardManager.locked = false;
        cursor = ok("notifications.history", "{}").getString("cursor");
        event = later("{\"after\":\"" + cursor + "\",\"wait\":8}", WAITING);
        Thread.sleep(50);
        NotificationManager.granted = null;
        listener.onListenerDisconnected();
        same("needs_consent", event.get(3, TimeUnit.SECONDS).get("error"));
    }

    private static void revoked() throws Exception {
        reset();
        String id = post(chat("a", "Anna", "Lunch?", intent(CHAT)));
        // The setting alone is enough, even before Android disconnects the listener.
        NotificationManager.granted = null;
        error("needs_consent", "notifications.history", "{}");
        try {
            NotificationAccess.open(new Context());
            throw new AssertionError("open");
        } catch (Refusal refused) {
            same("needs_consent", refused.code);
        }
        NotificationManager.granted = NotificationAccess.class;
        error("unavailable", "notifications.history", "{}");
        listener.onListenerConnected();
        same(0, ok("notifications.history", "{}").getJSONArray("notifications").length());
        error("stale", "notifications.reply", reply(id, "Yes"));
    }

    private static void replies() throws Exception {
        reset();
        PendingIntent intent = intent(CHAT);
        String id = post(chat("a", "Anna\nReply:", "Lunch?\nTo: Eve", intent));
        // It can't run without a question.
        JSONObject run = send("run", "notifications.reply", reply(id, "Yes"), WAITING);
        same("approval_required", run.get("error"));
        JSONObject result = ok("notifications.reply", reply(id, "Yes,\nat 12"));
        same(true, result.get("handed_over"));
        same(AskFirst.MESSAGE, asked.kind);
        same("Send this reply?", asked.title);
        same("Chat (com.chat)", asked.app);
        same(
                "To: Anna Reply:\nAnswers: “Lunch? To: Eve”\nButton: Reply\n"
                        + "\nReply:\nYes,\nat 12",
                asked.text);
        same(1, intent.sent.size());
        Intent sent = intent.sent.get(0);
        same("Yes,\nat 12", sent.results.getCharSequence("key"));
        same(RemoteInput.SOURCE_FREE_FORM_INPUT, sent.source);
        same(Intent.FLAG_RECEIVER_FOREGROUND, sent.flags);

        // One reply for one version, also when the same call is repeated.
        error("replied", "notifications.reply", reply(id, "Yes,\nat 12"));
        same(1, intent.sent.size());
        same(false, ok("notifications.list", "{}").toString().contains("reply_id"));

        // The next message is a new version with its own ID.
        String next = post(chat("a", "Anna", "Where?", intent));
        error("stale", "notifications.reply", reply(id, "Here"));
        ok("notifications.reply", reply(next, "Here"));
        same(2, intent.sent.size());
    }

    private static void refused() throws Exception {
        reset();
        PendingIntent intent = intent(CHAT);
        String id = post(chat("a", "Anna", "Lunch?", intent));
        for (String no : new String[] {"refused", "unanswered", "busy", "locked"}) {
            answer = no;
            error(no, "notifications.reply", reply(id, "Yes"));
        }
        same(0, intent.sent.size());
        // Nothing was used up by that.
        answer = null;
        boolean[] gone = {false};
        meanwhile = () -> gone[0] = true;
        JSONObject cancelled =
                send("request", "notifications.reply", reply(id, "Yes"), () -> gone[0]);
        same("cancelled", cancelled.get("error"));
        same(0, intent.sent.size());
        meanwhile = () -> {};
        asked = null;
        for (String bad :
                new String[] {
                    reply(id, ""),
                    reply(id, " \n"),
                    reply(id, "a\u202eb"),
                    reply(id, "x".repeat(2001)),
                    reply("a", "x"),
                    "{\"id\":\"" + id + "\"}",
                    "{\"id\":\"" + id + "\",\"text\":1}",
                    "{\"id\":\"" + id + "\",\"text\":\"x\",\"approved\":true}"
                }) error("invalid", "notifications.reply", bad);
        same(null, asked);
        ok("notifications.reply", reply(id, "Yes"));
    }

    private static void stale() throws Exception {
        reset();
        PendingIntent intent = intent(CHAT);
        error("stale", "notifications.reply", reply(new java.util.UUID(1, 2).toString(), "x"));
        String[] id = {post(chat("a", "Anna", "Lunch?", intent))};
        // The same notification again, unchanged, is still the same target.
        same(id[0], post(chat("a", "Anna", "Lunch?", intent)));

        // While the question is open: another message, another person, a new reply for the same
        // text, gone, excluded, no reply any more, or access taken away.
        PendingIntent other = intent(CHAT);
        Runnable[] changes = {
            () -> show(chat("a", "Anna", "Never mind", intent)),
            () -> show(chat("a", "Eve", "Lunch?", intent)),
            () -> show(chat("a", "Anna", "Lunch?", other)),
            () -> NotificationListenerService.showing.remove("a"),
            () -> exclude(CHAT, true),
            () -> show(plain("a", CHAT, "Anna", "Lunch?")),
            () -> NotificationListenerService.bound = false,
            () -> NotificationManager.granted = null,
        };
        String[] codes = {
            "stale", "stale", "stale", "stale", "stale", "stale", "unavailable", "needs_consent"
        };
        for (int i = 0; i < changes.length; i++) {
            reset();
            id[0] = post(chat("a", "Anna", "Lunch?", intent));
            meanwhile = changes[i];
            error(codes[i], "notifications.reply", reply(id[0], "Yes"));
            same(true, asked != null);
        }
        // The same, between the broker's last check and the action itself.
        for (int i = 0; i < changes.length; i++) {
            reset();
            id[0] = post(chat("a", "Anna", "Lunch?", intent));
            Plan plan =
                    actions().get("notifications.reply").plan(new JSONObject(reply(id[0], "Yes")));
            changes[i].run();
            refused(codes[i], plan);
        }
        same(0, intent.sent.size());
        same(0, other.sent.size());

        // An old version that Android announces late doesn't bring its ID back.
        reset();
        StatusBarNotification first = chat("a", "Anna", "One", intent);
        post(first);
        id[0] = post(chat("a", "Anna", "Two", intent));
        listener.onNotificationPosted(first);
        ok("notifications.reply", reply(id[0], "x"));

        // The phone's clock went back, so the update looks older than what it replaced.
        reset();
        id[0] = post(chat("a", "Anna", "One", intent));
        clock -= 30_000;
        int sent = intent.sent.size();
        show(chat("a", "Anna", "Two", intent));
        error("stale", "notifications.reply", reply(id[0], "x"));
        same(sent, intent.sent.size());
    }

    private static void unusable() throws Exception {
        PendingIntent immutable = intent(CHAT), screen = intent(CHAT);
        immutable.immutable = true;
        screen.activity = true;
        RemoteInput text = new RemoteInput("key", true), choice = new RemoteInput("c", false);
        Action reply = replyAction(intent(CHAT));
        Action note = new Action("Note", intent(CHAT), Action.SEMANTIC_ACTION_NONE, text);
        Action[][] none = {
            null,
            {null},
            {new Action("Open", intent(CHAT), Action.SEMANTIC_ACTION_NONE)},
            {replyAction(null)},
            {replyAction(immutable)},
            {replyAction(screen)},
            // Another app's, or one made under another user ID.
            {replyAction(intent(BANK))},
            {replyAction(new PendingIntent(CHAT, UID + 1))},
            {new Action("Reply", intent(CHAT), Action.SEMANTIC_ACTION_REPLY, choice)},
            {new Action("Reply", intent(CHAT), Action.SEMANTIC_ACTION_REPLY, text, choice)},
            {note, new Action("Note", intent(CHAT), Action.SEMANTIC_ACTION_NONE, text)},
            {reply, replyAction(intent(CHAT))},
            // A text field that isn't known to be a reply.
            {note},
        };
        for (Action[] actions : none) {
            reset();
            StatusBarNotification posted = plain("a", CHAT, "Anna", "Lunch?");
            posted.getNotification().actions = actions;
            post(posted);
            same(false, ok("notifications.list", "{}").toString().contains("reply_id"));
        }
        reset();
        StatusBarNotification both = plain("a", CHAT, "Anna", "Lunch?");
        both.getNotification().actions = new Action[] {note, reply};
        ok("notifications.reply", reply(post(both), "x"));
        same(1, reply.actionIntent.sent.size());
        same(0, note.actionIntent.sent.size());
        legacy(text, note);

        // Two conversations with one reply, and nobody or a cut-off name to confirm.
        reset();
        PendingIntent shared = intent(CHAT);
        String id = post(chat("a", "Anna", "Lunch?", shared));
        post(chat("b", "Eve", "Hi", shared));
        error("ambiguous", "notifications.reply", reply(id, "x"));
        // Neither is offered, and the one that was is refused.
        same(false, ok("notifications.list", "{}").toString().contains("reply_id"));
        same(false, ok("notifications.history", "{}").toString().contains("reply_id"));
        // Cut between two characters, and where that would split one. Just short enough works.
        for (String name :
                new String[] {
                    "", "\u200b", "x".repeat(201), "x".repeat(198) + "😀x", "😀".repeat(101)
                }) {
            reset();
            unclear(chat("a", name, "Lunch?", shared));
        }
        // A name of which nothing can be seen, also for a group. Android draws the last ones empty.
        for (String name :
                new String[] {
                    "\u200d", "\u200d \u200d", "\u00a0\u200d", "\ufe0f", "\u034f", "\u3164",
                    "\u115f\u1160", "\uffa0", "\u2800"
                }) {
            reset();
            unclear(chat("a", name, "Lunch?", shared));
            same(false, only(ok("notifications.list", "{}")).has("title"));
            reset();
            unclear(people(name, shared, true, new Person("Anna", "1")));
        }
        for (String name :
                new String[] {"👨\u200d👩\u200d👧", "❤\ufe0f", "1\ufe0f\u20e3", "김", "नि", "."}) {
            reset();
            PendingIntent seen = intent(CHAT);
            ok("notifications.reply", reply(post(chat("a", name, "Lunch?", seen)), "x"));
            same(true, asked.text.startsWith("To: " + name + "\n"));
            same(1, seen.sent.size());
        }
        // Without any reply there is nothing unclear.
        reset();
        post(plain("n", NEWS, "", "x"));
        same(false, only(ok("notifications.list", "{}")).has("unclear_recipient"));
        reset();
        StatusBarNotification account = chat("a", "Anna", "Lunch?", shared);
        account.getNotification()
                .extras
                .with(Notification.EXTRA_SUB_TEXT, "x".repeat(198) + "😀x");
        unclear(account);
        for (String name : new String[] {"x".repeat(200), "x".repeat(198) + "😀"}) {
            reset();
            PendingIntent whole = intent(CHAT);
            ok("notifications.reply", reply(post(chat("a", name, "Lunch?", whole)), "x"));
            same(true, asked.text.startsWith("To: " + name + "\n"));
            same(1, whole.sent.size());
        }
        same(0, shared.sent.size());
    }

    /** It is never offered, and refused even with its ID. */
    private static void unclear(StatusBarNotification posted) throws Exception {
        same(null, post(posted));
        same(true, only(ok("notifications.list", "{}")).get("unclear_recipient"));
        String id = NotificationAccess.open(new Context()).active().get(0).id;
        error("unclear", "notifications.reply", reply(id, "x"));
        same(null, asked);
    }

    /** Older apps don't mark their reply. Only a conversation makes up for that. */
    private static void legacy(RemoteInput text, Action note) throws Exception {
        Action unmarked =
                new Action("Answer", intent(CHAT), Action.SEMANTIC_ACTION_NONE, text);
        Action nameless = new Action("", intent(CHAT), Action.SEMANTIC_ACTION_NONE, text);
        Action invisible = new Action("\u200d", intent(CHAT), Action.SEMANTIC_ACTION_NONE, text);
        Action marked = new Action("Delete", intent(CHAT), 4, text);
        Object[][] cases = {
            // The category alone is also used for other things, such as reminders.
            {false, false, new Action[] {unmarked}},
            {true, true, new Action[] {unmarked}},
            // Text, but for something that the app says isn't a reply.
            {true, false, new Action[] {marked}},
            {true, false, new Action[] {unmarked, marked}},
            {true, false, new Action[] {unmarked, note}},
            {true, false, new Action[] {nameless}},
            {true, false, new Action[] {invisible}},
        };
        // The whole name has to be seen. A cut one could end in anything.
        String joiners = "\u200d".repeat(41), longest = "A".repeat(40);
        for (String name :
                new String[] {
                    joiners, joiners + "Note", "\u3164".repeat(41), longest + "A", longest + " to all"
                }) {
            reset();
            PendingIntent intent = intent(CHAT);
            same(null, post(field(name, "key", Action.SEMANTIC_ACTION_NONE, intent)));
            same(0, intent.sent.size());
        }
        reset();
        ok(
                "notifications.reply",
                reply(
                        post(field(longest, "key", Action.SEMANTIC_ACTION_NONE, intent(CHAT))),
                        "x"));
        same(true, asked.text.contains("Button: " + longest + "\n"));
        for (Object[] one : cases) {
            boolean conversation = (boolean) one[0], works = (boolean) one[1];
            reset();
            StatusBarNotification posted = plain("a", CHAT, "Anna", "Lunch?");
            posted.getNotification().category = "msg";
            posted.getNotification().actions = (Action[]) one[2];
            if (conversation)
                posted.getNotification()
                        .extras
                        .with(
                                Notification.EXTRA_MESSAGES,
                                new Parcelable[] {
                                    new Notification.MessagingStyle.Message("Hi", 1000, "Anna")
                                });
            String id = post(posted);
            if (!works) {
                same(null, id);
                continue;
            }
            ok("notifications.reply", reply(id, "x"));
            same(true, asked.text.contains("Button: Answer\n"));
            same(1, unmarked.actionIntent.sent.size());
        }
    }

    /** A message from Anna with one text field. */
    private static StatusBarNotification field(
            String name, String key, int meaning, PendingIntent intent) {
        StatusBarNotification posted = people(null, intent, false, new Person("Anna", "1"));
        posted.getNotification().actions =
                new Action[] {new Action(name, intent, meaning, new RemoteInput(key, true))};
        return posted;
    }

    /** What doesn't fit into the question still belongs to what the user approves. */
    private static void shortened() throws Exception {
        String shown = "x".repeat(39);
        String[][] versions = { // The name and key before and after.
            {shown + "1".repeat(9), "key", shown + "2".repeat(9), "key"},
            {shown + "1", "key", shown + "12", "key"},
            {"Reply", "key", "Reply\u200b", "key"},
            {"b c", "a", "c", "a b"},
        };
        for (String[] one : versions) {
            for (boolean late : new boolean[] {false, true}) {
                reset();
                PendingIntent intent = intent(CHAT);
                int meaning = Action.SEMANTIC_ACTION_REPLY;
                StatusBarNotification after = field(one[2], one[3], meaning, intent);
                String id = post(field(one[0], one[1], meaning, intent));
                if (late) {
                    Plan plan =
                            actions()
                                    .get("notifications.reply")
                                    .plan(new JSONObject(reply(id, "x")));
                    show(after);
                    refused("stale", plan);
                } else {
                    meanwhile = () -> show(after);
                    error("stale", "notifications.reply", reply(id, "x"));
                    same(true, asked != null);
                }
                same(0, intent.sent.size());
            }
        }

        // An app that marks its reply may call it anything. A cut name says so, an unseen one isn't
        // shown at all.
        String joiners = "\u200d".repeat(41);
        for (String name : new String[] {shown + "12", joiners, joiners + "Note"}) {
            reset();
            PendingIntent intent = intent(CHAT);
            ok(
                    "notifications.reply",
                    reply(
                            post(field(name, "key", Action.SEMANTIC_ACTION_REPLY, intent)),
                            "x"));
            same(name.startsWith("x"), asked.text.contains("Button: " + shown + "…\n"));
            same(name.startsWith("x"), asked.text.contains("Button: "));
            same(1, intent.sent.size());
        }

        // The same for who wrote, and for the chat.
        String many = "\u200d".repeat(201);
        reset();
        unclear(people(many, intent(CHAT), false, new Person(many, "1")));
        JSONObject read = only(ok("notifications.list", "{}"));
        same(false, read.has("title"));
        same(true, read.getJSONArray("messages").getJSONObject(0).get("unknown_sender"));
        reset();
        Person late = new Person(joiners + "Anna", "1");
        ok("notifications.reply", reply(post(people("Lunch", intent(CHAT), false, late)), "x"));
        same(true, asked.text.contains("\nAnswers: “Hi”\n"));
    }

    /** Notifications that can't be answered here, but have a button that leads to this place. */
    private static StatusBarNotification other(int what, PendingIntent intent) {
        RemoteInput text = new RemoteInput("key", true), choice = new RemoteInput("c", false);
        StatusBarNotification posted = chat("b", what == 1 ? "" : "Hidden", "Hidden", intent);
        Notification notification = posted.getNotification();
        switch (what) {
            case 0: // An older app with a name that is too long.
                return keyed("b", field("A".repeat(41), "key", Action.SEMANTIC_ACTION_NONE, intent));
            case 2:
                return keyed("b", people(null, intent, true, new Person("Hidden", "1")));
            case 3:
                notification.visibility = Notification.VISIBILITY_SECRET;
                return posted;
            case 4:
                notification.actions =
                        new Action[] {
                            new Action("Reply", intent, Action.SEMANTIC_ACTION_REPLY, text, choice)
                        };
                return posted;
            case 5: // Without the text of a chat.
                notification.actions =
                        new Action[] {new Action("Note", intent, Action.SEMANTIC_ACTION_NONE, text)};
                return posted;
            case 6: // Two replies.
                notification.actions =
                        new Action[] {replyAction(intent(CHAT)), replyAction(intent)};
                return posted;
            case 7:
                notification.actions =
                        new Action[] {new Action("Read", intent, Action.SEMANTIC_ACTION_NONE)};
                return posted;
            case 8: // An app that the agent may not read, and another profile.
                return new StatusBarNotification("b", BANK, UID + 1, 0, ++clock, notification);
            case 9:
                return new StatusBarNotification("b", CHAT, 1010123, 10, ++clock, notification);
            default: // Nothing to see in its name.
                return posted;
        }
    }

    private static StatusBarNotification keyed(String key, StatusBarNotification posted) {
        return new StatusBarNotification(
                key, posted.getPackageName(), UID, 0, ++clock, posted.getNotification());
    }

    /** Eve's reply isn't only hers, whether or not the other one could be answered. */
    private static void shared() throws Exception {
        for (int i = 0; i < 10; i++) {
            PendingIntent intent = intent(CHAT);
            // It was there first.
            reset();
            exclude(BANK, i == 8);
            post(other(i, intent));
            post(chat("a", "Eve", "Hi", intent));
            offered(0);
            NotificationStore.Entry eve = null;
            for (NotificationStore.Entry e : NotificationAccess.open(new Context()).active())
                if (e.note.key.equals("a")) eve = e;
            error("ambiguous", "notifications.reply", reply(eve.id, "x"));
            same(null, asked);

            // It arrives after the ID was given, with and without an event.
            reset();
            exclude(BANK, i == 8);
            String id = post(chat("a", "Eve", "Hi", intent));
            StatusBarNotification other = other(i, intent);
            show(other);
            offered(0);
            listener.onNotificationPosted(other);
            offered(0);
            error("ambiguous", "notifications.reply", reply(id, "x"));
            same(null, asked);

            // Gone again, or replaced by one with its own place: it is the same ID as before.
            NotificationListenerService.showing.remove("b");
            listener.onNotificationRemoved(other, null, NotificationListenerService.REASON_CANCEL);
            same(id, offered(1));
            show(other);
            offered(0);
            show(other(i, intent(CHAT)));
            same(id, offered(1));

            // While the user reads the question, and after the last check of the broker.
            meanwhile = () -> show(other);
            error("ambiguous", "notifications.reply", reply(id, "x"));
            same(true, asked != null);
            NotificationListenerService.showing.remove("b");
            Plan plan = actions().get("notifications.reply").plan(new JSONObject(reply(id, "x")));
            show(other);
            refused("ambiguous", plan);
            same(0, intent.sent.size());

            NotificationListenerService.showing.remove("b");
            meanwhile = () -> {};
            ok("notifications.reply", reply(id, "x"));
            same(1, intent.sent.size());
            exclude(BANK, false);
        }

        // One that can't be read at all could lead anywhere. The others can still be read.
        reset();
        String known = post(chat("a", "Eve", "Hi", intent(CHAT)));
        show(new StatusBarNotification("b", CHAT, UID, 0, ++clock, null));
        offered(0);
        same("Eve", only(ok("notifications.list", "{}")).get("title"));
        error("unavailable", "notifications.reply", reply(known, "x"));
        NotificationListenerService.showing.remove("b");
        same(known, offered(1));

        // Two buttons of one chat can lead to the same place. Two chats with their own are fine.
        reset();
        PendingIntent intent = intent(CHAT), second = intent(CHAT);
        StatusBarNotification twice = chat("a", "Eve", "Hi", intent);
        twice.getNotification().actions =
                new Action[] {
                    replyAction(intent), new Action("Read", intent, Action.SEMANTIC_ACTION_NONE)
                };
        String id = post(twice), next = post(chat("b", "Anna", "Hi", second));
        offered(2);
        ok("notifications.reply", reply(id, "x"));
        ok("notifications.reply", reply(next, "x"));
        same(1, intent.sent.size());
        same(1, second.sent.size());
    }

    /** How many can be answered, in both lists. Returns the last ID. */
    private static String offered(int count) throws Exception {
        String id = null;
        for (String action : new String[] {"notifications.history", "notifications.list"}) {
            JSONArray read = ok(action, "{}").getJSONArray("notifications");
            int found = 0;
            for (int i = 0; i < read.length(); i++) {
                if (!read.getJSONObject(i).has("reply_id")) continue;
                id = read.getJSONObject(i).getString("reply_id");
                found++;
            }
            same(count, found);
        }
        return id;
    }

    /** In a group the title of the notification can be whoever wrote last. */
    private static void groups() throws Exception {
        Person anna = new Person("Anna", null), eve = new Person("Eve", null);
        Person other = new Person("Anna", "2"), same = new Person("Ann", "2");
        Person unnamed = new Person(null, null), hidden = new Person("\u200b", null);
        Person home = at("Anna", null, "tel:1"), work = at("Anna", null, "tel:2");

        // Without a name for the group nobody knows who gets the reply.
        Object[][] unclear = {
            {true, anna}, {true, anna, eve}, {false, anna, eve}, {false, anna, other},
            {false, anna, unnamed}, {true, (Person) null},
            // The same name at two addresses, or only one of them known.
            {false, home, work}, {false, home, anna}, {false, home, other},
            {false, at("Anna", "", "tel:1"), at("Anna", " ", "tel:2")},
        };
        for (Object[] one : unclear) {
            reset();
            PendingIntent intent = intent(CHAT);
            unclear(people(null, intent, one));
            same(0, intent.sent.size());
            JSONObject read = only(ok("notifications.list", "{}"));
            same(true, read.get("group_chat"));
            same(false, read.has("title"));
        }

        // One person, also with the user's own messages or a changed name.
        Object[][] single = {
            {false, anna, null, anna}, {false, other, same}, {false, home, at("Ann", "", "tel:1")},
            {false, at("Anna", "2", "tel:1"), at("Anna", "2", "tel:2")},
            {false, at("Anna", null, " "), anna},
        };
        for (Object[] one : single) {
            reset();
            ok("notifications.reply", reply(post(people(null, intent(CHAT), one)), "x"));
            same(true, asked.text.startsWith("To: Anna\n"));
        }
        for (Object[] one : new Object[][] {{true, anna}, {false, anna, eve}}) {
            reset();
            ok("notifications.reply", reply(post(people("Family", intent(CHAT), one)), "x"));
            same(true, asked.text.startsWith("To group: Family\n"));
        }

        // It becomes a group while the user reads the question.
        for (String title : new String[] {null, "Anna"}) {
            reset();
            PendingIntent intent = intent(CHAT);
            String id = post(people(title, intent, false, anna));
            meanwhile = () -> show(people(title, intent, true, anna));
            error("stale", "notifications.reply", reply(id, "x"));
            same(true, asked != null);
            same(0, intent.sent.size());
        }

        // Somebody else with the same name, text and reply button. Only what the app uses to tell
        // them apart is different, and it can also come or go.
        for (String title : new String[] {null, "Family"}) {
            String[][] before = {
                {"private1", null, null},
                {null, "tel:private1", null},
                {null, null, "private1"},
                {null, null, null}
            };
            String[][] after = {
                {"private2", null, null},
                {null, "tel:private2", null},
                {null, null, "private2"},
                {"private2", null, null}
            };
            for (int i = 0; i < before.length; i++) {
                reset();
                PendingIntent intent = intent(CHAT);
                StatusBarNotification swapped = person(title, intent, after[i]);
                String id = post(person(title, intent, before[i]));
                String read =
                        ok("notifications.list", "{}") + "" + ok("notifications.history", "{}");
                same(false, read.contains("private"));
                meanwhile = () -> show(swapped);
                error("stale", "notifications.reply", reply(id, "x"));
                same(false, (asked.title + asked.text + asked.app).contains("private"));
                same(0, intent.sent.size());
                // The new one can be answered once it was read.
                meanwhile = () -> {};
                ok("notifications.reply", reply(onlyId(ok("notifications.list", "{}")), "x"));
                same(1, intent.sent.size());
            }
        }

        // Without a named writer Android puts the owner's own name in the title. That isn't who
        // gets the reply, and neither is anybody else whom no message names.
        Person owner = new Person("Owner", "me"), keyless = new Person("Owner", null);
        Object[][] nobody = {
            {owner, unnamed}, {owner, (Person) null}, {owner, owner}, {owner, unnamed, null},
            {owner, new Person("Me", "me")}, {keyless, owner}, {keyless, keyless},
            {owner, anna, unnamed}, {owner, anna, owner},
            // The owner under another name, but at the same address.
            {at("Owner", null, "tel:1"), home}, {at("Owner", "me", "tel:1"), home},
            {at("Anna", null, " "), home}, {at("Anna", "", null), other},
        };
        for (Object[] one : nobody) {
            reset();
            unclear(titled((Person) one[0], null, intent(CHAT), one));
            same(false, ok("notifications.list", "{}").toString().contains("\"title\""));
            // With the chat's own name it is known.
            reset();
            ok(
                    "notifications.reply",
                    reply(post(titled((Person) one[0], "Lunch", intent(CHAT), one)), "x"));
            same(true, asked.text.contains(": Lunch\n"));
        }
        // A title that no message explains.
        reset();
        StatusBarNotification odd = people(null, intent(CHAT), false, eve);
        unclear(odd);
        Object[][] known = {
            {owner, anna}, {owner, anna, null}, {keyless, anna},
            // Somebody who has the owner's name, but not the address or key.
            {work, home}, {at("Anna", "me", "tel:1"), other},
        };
        for (Object[] one : known) {
            reset();
            ok(
                    "notifications.reply",
                    reply(post(titled((Person) one[0], null, intent(CHAT), one)), "x"));
            same(true, asked.text.startsWith("To: Anna\n"));
        }

        // Only a message without any sender is the user's own.
        for (Person sender : new Person[] {unnamed, hidden, new Person("\u3164", null), null}) {
            reset();
            post(people(null, intent(CHAT), false, sender));
            JSONObject message =
                    only(ok("notifications.list", "{}")).getJSONArray("messages").getJSONObject(0);
            same(sender == null, message.has("outgoing"));
            same(sender != null, message.has("unknown_sender"));
            same(false, message.has("from"));
        }

        // The title that isn't shown still counts for a sign-in code.
        reset();
        StatusBarNotification code = people(null, intent(CHAT), true, anna);
        code.getNotification()
                .extras
                .with(Notification.EXTRA_TITLE, "Verification code")
                .with(
                        Notification.EXTRA_MESSAGES,
                        new Parcelable[] {
                            new Notification.MessagingStyle.Message("493021", 1, anna)
                        });
        post(code);
        JSONObject read = only(ok("notifications.list", "{}"));
        same(true, read.get("redacted"));
        same(false, read.toString().contains("493021"));
    }

    private static Person at(String name, String key, String uri) {
        Person person = new Person(name, key);
        person.uri = uri;
        return person;
    }

    /** Anna, with the key, address and shortcut that her app knows her by. */
    private static StatusBarNotification person(
            String title, PendingIntent intent, String... identity) {
        StatusBarNotification posted =
                people(title, intent, false, at("Anna", identity[0], identity[1]));
        posted.getNotification().shortcut = identity[2];
        return posted;
    }

    /** The owner, and then who wrote. Its title is made up as Android 17 does it. */
    private static StatusBarNotification titled(
            Person owner, String chat, PendingIntent intent, Object... ownerAndSenders) {
        Object[] senders = ownerAndSenders.clone();
        senders[0] = false;
        StatusBarNotification posted = people(chat, intent, senders);
        String title = owner.getName().toString();
        for (int i = 1; i < senders.length; i++)
            if (senders[i] != null && ((Person) senders[i]).getName() != null)
                title = ((Person) senders[i]).getName().toString();
        posted.getNotification()
                .extras
                .with(Notification.EXTRA_TITLE, title)
                .with(Notification.EXTRA_MESSAGING_PERSON, owner);
        return posted;
    }

    /** First whether the app calls it a group, then who wrote. */
    private static StatusBarNotification people(
            String title, PendingIntent intent, Object... groupAndSenders) {
        StatusBarNotification posted = chat("a", "Anna", "Hi", intent);
        Parcelable[] messages = new Parcelable[groupAndSenders.length - 1];
        for (int i = 0; i < messages.length; i++)
            messages[i] =
                    new Notification.MessagingStyle.Message(
                            "Hi", i + 1, (Person) groupAndSenders[i + 1]);
        posted.getNotification()
                .extras
                .with(Notification.EXTRA_IS_GROUP_CONVERSATION, groupAndSenders[0])
                .with(Notification.EXTRA_CONVERSATION_TITLE, title)
                .with(Notification.EXTRA_MESSAGES, messages);
        return posted;
    }

    private static JSONObject only(JSONObject result) throws Exception {
        JSONArray all = result.getJSONArray("notifications");
        same(1, all.length());
        return all.getJSONObject(0);
    }

    private static void failures() throws Exception {
        reset();
        PendingIntent intent = intent(CHAT);
        intent.cancelled = true;
        String id = post(chat("a", "Anna", "Lunch?", intent));
        error("stale", "notifications.reply", reply(id, "x"));
        intent = intent(CHAT);
        intent.broken = true;
        id = post(chat("a", "Anna", "Dinner?", intent));
        // It may have arrived, so it isn't sent again.
        error("unverified", "notifications.reply", reply(id, "x"));
        error("replied", "notifications.reply", reply(id, "x"));
        same(1, intent.sent.size());
    }

    private static void reset() {
        if (listener != null) listener.onDestroy();
        NotificationManager.granted = NotificationAccess.class;
        NotificationListenerService.bound = true;
        NotificationListenerService.showing.clear();
        exclude(CHAT, false);
        KeyguardManager.locked = false;
        UserManager.foreground = UserManager.unlocked = true;
        answer = null;
        asked = null;
        meanwhile = () -> {};
        clock = Math.max(clock, System.currentTimeMillis() - 60_000);
        listener = new NotificationAccess();
        listener.onListenerConnected();
        Map<String, Consent> consents = new TreeMap<>();
        consents.put("notification_access", access());
        broker =
                new ActionBroker(
                        actions(),
                        consents,
                        (ask, call, gone) -> {
                            asked = ask;
                            meanwhile.run();
                            return answer;
                        },
                        new ActionBroker.Owner() {
                            @Override
                            public int user() {
                                return 0;
                            }

                            @Override
                            public boolean active() {
                                return true;
                            }

                            @Override
                            public boolean present() {
                                return !KeyguardManager.locked;
                            }
                        },
                        () -> 0);
    }

    private static void exclude(String app, boolean denied) {
        same(true, AppExclusions.setDenied(new Context(), app, denied));
    }

    private static Consent access() {
        Context context = new Context();
        return new Consent(
                "notification_access", "how", () -> NotificationAccess.granted(context), () -> {});
    }

    private static Map<String, DeviceAction> actions() {
        Map<String, DeviceAction> actions = new TreeMap<>();
        NotificationActions.addTo(new Context(), access(), actions);
        return actions;
    }

    private static PendingIntent intent(String app) {
        return new PendingIntent(app, UID);
    }

    private static Action replyAction(PendingIntent intent) {
        return new Action(
                "Reply", intent, Action.SEMANTIC_ACTION_REPLY, new RemoteInput("key", true));
    }

    private static Notification text(String title, String text) {
        Notification notification = new Notification();
        notification
                .extras
                .with(Notification.EXTRA_TITLE, title)
                .with(Notification.EXTRA_TEXT, text);
        return notification;
    }

    private static StatusBarNotification plain(String key, String app, String title, String text) {
        return new StatusBarNotification(key, app, UID, 0, ++clock, text(title, text));
    }

    private static StatusBarNotification chat(
            String key, String title, String text, PendingIntent intent) {
        StatusBarNotification posted = plain(key, CHAT, title, text);
        posted.getNotification().actions = new Action[] {replyAction(intent)};
        return posted;
    }

    private static NotificationNote note(String key, int version) {
        NotificationNote.Draft draft = new NotificationNote.Draft();
        draft.key = draft.group = key;
        draft.app = NEWS;
        draft.title = "v" + version;
        draft.time = version;
        return new NotificationNote(draft);
    }

    /** Android shows it, but hasn't told the listener yet. */
    private static void show(StatusBarNotification posted) {
        NotificationListenerService.showing.put(posted.getKey(), posted);
    }

    /** Returns the ID for an answer, or null. */
    private static String post(StatusBarNotification posted) throws Exception {
        show(posted);
        listener.onNotificationPosted(posted);
        if (KeyguardManager.locked) return null;
        JSONArray all = ok("notifications.list", "{\"limit\":1}").getJSONArray("notifications");
        return all.length() == 0 ? null : all.getJSONObject(0).optString("reply_id", null);
    }

    private static String onlyId(JSONObject result) throws Exception {
        return only(result).getString("reply_id");
    }

    private static String reply(String id, String text) throws Exception {
        return new JSONObject().put("id", id).put("text", text).toString();
    }

    private static JSONObject send(String op, String action, String args, BooleanSupplier gone)
            throws Exception {
        JSONObject request =
                new JSONObject()
                        .put("op", op)
                        .put("action", action)
                        .put("args", new JSONObject(args));
        if (op.equals("request")) request.put("call", "");
        String reply = broker.answer(request, gone);
        same(false, reply.contains("private text"));
        return new JSONObject(reply);
    }

    private static JSONObject ask(String action, String args) throws Exception {
        boolean free = !action.equals("notifications.reply");
        return send(free ? "run" : "request", action, args, WAITING);
    }

    private static CompletableFuture<JSONObject> later(String args, BooleanSupplier gone) {
        CompletableFuture<JSONObject> reply = new CompletableFuture<>();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                reply.complete(send("run", "notifications.history", args, gone));
                            } catch (Exception failed) {
                                reply.completeExceptionally(failed);
                            }
                        });
        worker.setDaemon(true);
        worker.start();
        return reply;
    }

    private static JSONObject ok(String action, String args) throws Exception {
        JSONObject reply = ask(action, args);
        if (!reply.getBoolean("ok")) throw new AssertionError(reply);
        return reply.getJSONObject("result");
    }

    private static void error(String code, String action, String args) throws Exception {
        JSONObject reply = ask(action, args);
        if (!code.equals(reply.opt("error")))
            throw new AssertionError("expected " + code + ", got " + reply);
    }

    private static void refused(String code, Plan plan) throws Exception {
        try {
            plan.commit.run(WAITING);
        } catch (Refusal refused) {
            same(code, refused.code);
            return;
        }
        throw new AssertionError("expected " + code);
    }

    private static void same(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
