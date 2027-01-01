package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Receives notifications while the user allows it in Android's Notification access settings. They
 * stay in this process until an agent asks for them, and go when that access does. Nothing is
 * written to a file or a log.
 */
public final class NotificationAccess extends NotificationListenerService {
    /** Apps that show what the agent itself wrote. */
    private static final Set<String> OWN = Set.of(Access.ASSISTANT, MobileChat.PACKAGE);

    private static volatile NotificationAccess connected;
    private final NotificationStore store = new NotificationStore();

    static ComponentName component(Context context) {
        return new ComponentName(context, NotificationAccess.class);
    }

    static boolean granted(Context context) {
        return context.getSystemService(NotificationManager.class)
                .isNotificationListenerAccessGranted(component(context));
    }

    /** The connected service, after every check that a read or a reply needs at this moment. */
    static NotificationAccess open(Context context) throws Refusal {
        NotificationAccess service = connected;
        if (!granted(context)) {
            if (service != null) service.forget();
            throw new Refusal("needs_consent");
        }
        UserManager users = context.getSystemService(UserManager.class);
        if (!users.isUserForeground()
                || !users.isUserUnlocked()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked())
            throw new Refusal("locked");
        if (service == null) throw new Refusal("unavailable"); // Android hasn't connected it yet.
        return service;
    }

    @Override
    public void onListenerConnected() {
        synchronized (this) {
            store.begin(System.currentTimeMillis());
            try {
                for (StatusBarNotification posted : showing()) post(posted, false);
            } catch (Refusal | RuntimeException unavailable) {
                // The next read asks Android again.
            }
        }
        connected = this;
    }

    @Override
    public void onListenerDisconnected() {
        forget();
    }

    @Override
    public void onDestroy() {
        forget();
        super.onDestroy();
    }

    /** Call it once the app is excluded, so that nothing comes back if it is allowed again. */
    static void forget(String app) {
        NotificationAccess service = connected;
        if (service == null) return;
        // Behind a notification that was let through just before.
        synchronized (service) {
            service.store.keep(kept -> !kept.equals(app));
        }
    }

    private void forget() {
        if (connected == this) connected = null;
        store.clear();
    }

    @Override
    public synchronized void onNotificationPosted(StatusBarNotification posted) {
        if (posted == null) return;
        // A read may already have seen a later version than the one that is announced here.
        StatusBarNotification latest = posted;
        try {
            StatusBarNotification[] now = getActiveNotifications(new String[] {posted.getKey()});
            if (now != null && now.length == 1 && now[0] != null) latest = now[0];
        } catch (RuntimeException unbound) {
            // Keep the one that came with the event.
        }
        post(latest, true);
    }

    @Override
    public void onNotificationRemoved(
            StatusBarNotification posted, RankingMap ranking, int reason) {
        if (posted == null) return;
        switch (reason) {
            case REASON_LOCKDOWN:
                store.begin(System.currentTimeMillis());
                return;
            case REASON_PACKAGE_BANNED:
            case REASON_CHANNEL_BANNED:
            case REASON_CLEAR_DATA:
                // The user doesn't want these notifications, or erased what they were about.
                if (mine(posted)) store.keep(app -> !app.equals(posted.getPackageName()));
                return;
            default:
                store.remove(posted.getKey());
        }
    }

    NotificationStore store() {
        store.keep(this::allowed);
        return store;
    }

    /** What is showing now, as Android reports it. The newest first. */
    synchronized List<NotificationStore.Entry> active() throws Refusal {
        List<NotificationStore.Entry> entries = new ArrayList<>();
        StatusBarNotification[] showing = showing();
        for (StatusBarNotification posted : showing) {
            NotificationStore.Entry entry = post(posted, false);
            if (entry != null) entries.add(entry);
        }
        Map<Object, Integer> uses;
        try {
            uses = uses(showing);
        } catch (RuntimeException malformed) {
            uses = Map.of(); // They can be read but not answered.
        }
        return store.sync(entries, uses);
    }

    /**
     * How many notifications lead to each place. That counts all that Android shows, also those
     * that can't be answered or read here. Nothing else is taken from them.
     */
    private static Map<Object, Integer> uses(StatusBarNotification[] showing) {
        Map<Object, Integer> uses = new HashMap<>();
        for (StatusBarNotification posted : showing)
            for (Object place : NotificationReader.places(posted))
                uses.merge(place, 1, Integer::sum);
        return uses;
    }

    /** The reply of exactly this version, checked against what Android shows now. */
    synchronized NotificationReader.Reply reply(NotificationStore.Entry entry) throws Refusal {
        NotificationReader.Reply reply = null;
        Map<Object, Integer> uses;
        StatusBarNotification[] showing = showing();
        try {
            uses = uses(showing);
            for (StatusBarNotification posted : showing) {
                if (!posted.getKey().equals(entry.note.key)) continue;
                if (post(posted, false) != entry) throw new Refusal("stale");
                reply = NotificationReader.reply(posted);
            }
        } catch (RuntimeException malformed) {
            throw new Refusal("unavailable");
        }
        if (reply == null || entry.note.redacted) throw new Refusal("stale");
        // Two conversations can't have the same reply. One of them would get the other's answer.
        if (uses.get(reply.intent) != 1) throw new Refusal("ambiguous");
        return reply;
    }

    private StatusBarNotification[] showing() throws Refusal {
        StatusBarNotification[] all;
        try {
            all = getActiveNotifications();
        } catch (RuntimeException unbound) {
            throw new Refusal("unavailable");
        }
        if (all == null) throw new Refusal("unavailable");
        return all;
    }

    private NotificationStore.Entry post(StatusBarNotification posted, boolean arrived) {
        try {
            if (!mine(posted) || !allowed(posted.getPackageName())) return null;
            NotificationReader.Reply reply = NotificationReader.reply(posted);
            NotificationNote note =
                    NotificationReader.note(posted, label(posted.getPackageName()));
            return store.post(
                    note,
                    reply == null || note.redacted || !note.clear ? null : reply.intent,
                    arrived);
        } catch (RuntimeException malformed) {
            return null; // Another app made it. Never log any part of it.
        }
    }

    /** Only the owner's own apps, not those of a work profile or a private space. */
    private static boolean mine(StatusBarNotification posted) {
        return posted != null && Process.myUserHandle().equals(posted.getUser());
    }

    private boolean allowed(String app) {
        return !app.equals(getPackageName())
                && !OWN.contains(app)
                && !AppExclusions.denied(this, app);
    }

    private String label(String app) {
        PackageManager apps = getPackageManager();
        try {
            return String.valueOf(apps.getApplicationLabel(apps.getApplicationInfo(app, 0)));
        } catch (PackageManager.NameNotFoundException | RuntimeException hidden) {
            return app;
        }
    }
}
