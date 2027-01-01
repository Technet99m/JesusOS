package android.content;

import android.net.Uri;

public final class Intent {
    public static final String ACTION_SENDTO = "sendto", ACTION_INSERT = "insert";
    public static final String ACTION_MAIN = "main", ACTION_VIEW = "view";
    public static final String CATEGORY_APP_CALENDAR = "calendar";

    public Intent(String action) {}

    public Intent(String action, Uri data) {}

    public Intent setDataAndType(Uri data, String type) {
        return this;
    }

    public Intent addCategory(String category) {
        return this;
    }

    public Intent setPackage(String name) {
        return this;
    }
}
