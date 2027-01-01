package android.service.notification;

import android.content.Context;
import java.util.LinkedHashMap;
import java.util.Map;

public abstract class NotificationListenerService extends Context {
    public static final int REASON_CANCEL = 2;
    public static final int REASON_PACKAGE_BANNED = 7;
    public static final int REASON_CHANNEL_BANNED = 17;
    public static final int REASON_CLEAR_DATA = 21;
    public static final int REASON_LOCKDOWN = 23;

    public static class RankingMap {}

    /** What Android shows, by key. */
    public static final Map<String, StatusBarNotification> showing = new LinkedHashMap<>();

    public static boolean bound;

    public StatusBarNotification[] getActiveNotifications() {
        if (!bound) throw new SecurityException("private text");
        return showing.values().toArray(new StatusBarNotification[0]);
    }

    public StatusBarNotification[] getActiveNotifications(String[] keys) {
        StatusBarNotification found = showing.get(keys[0]);
        return found == null ? new StatusBarNotification[0] : new StatusBarNotification[] {found};
    }

    public void onListenerConnected() {}

    public void onListenerDisconnected() {}

    public void onDestroy() {}

    public void onNotificationPosted(StatusBarNotification posted) {}

    public void onNotificationRemoved(
            StatusBarNotification posted, RankingMap ranking, int reason) {}
}
