package android.app;

import android.content.ComponentName;

public final class NotificationManager {
    public static Class<?> granted;

    public boolean isNotificationListenerAccessGranted(ComponentName listener) {
        return listener.type == granted;
    }
}
