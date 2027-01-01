package android.service.notification;

import android.app.Notification;
import android.os.UserHandle;

public class StatusBarNotification {
    private final String key, app;
    private final int uid, user;
    private final long time;
    private final Notification notification;
    public String group;

    public StatusBarNotification(
            String key, String app, int uid, int user, long time, Notification notification) {
        this.key = key;
        this.app = app;
        this.uid = uid;
        this.user = user;
        this.time = time;
        this.notification = notification;
        group = key;
    }

    public String getKey() {
        return key;
    }

    public String getPackageName() {
        return app;
    }

    public int getUid() {
        return uid;
    }

    public UserHandle getUser() {
        return new UserHandle(user);
    }

    public long getPostTime() {
        return time;
    }

    public String getGroupKey() {
        return group;
    }

    public Notification getNotification() {
        return notification;
    }
}
