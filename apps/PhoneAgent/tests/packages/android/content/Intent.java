package android.content;

import android.net.Uri;
import java.util.HashMap;
import java.util.Map;

public class Intent {
    public static final String ACTION_MAIN = "MAIN",
            CATEGORY_LAUNCHER = "LAUNCHER",
            EXTRA_INTENT = "INTENT";
    public static final int FLAG_ACTIVITY_NEW_TASK = 1,
            FLAG_ACTIVITY_NO_ANIMATION = 2,
            FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS = 4,
            FLAG_ACTIVITY_MULTIPLE_TASK = 8;
    public final Class<?> type;
    public final String action;
    public final Uri data;
    public final Map<String, Object> extras = new HashMap<>();
    public ComponentName component;
    public int flags;
    private String identifier;

    public Intent(Context context, Class<?> type) {
        this.type = type;
        action = null;
        data = null;
    }

    public Intent(String action) {
        this(action, null);
    }

    public Intent(String action, Uri data) {
        type = null;
        this.action = action;
        this.data = data;
    }

    public Intent addCategory(String category) {
        return this;
    }

    public Intent addFlags(int flags) {
        this.flags |= flags;
        return this;
    }

    public Intent setComponent(ComponentName component) {
        this.component = component;
        return this;
    }

    public Intent setIdentifier(String identifier) {
        this.identifier = identifier;
        return this;
    }

    public String getIdentifier() {
        return identifier;
    }

    public int getIntExtra(String name, int fallback) {
        return (Integer) extras.getOrDefault(name, fallback);
    }

    public <T> T getParcelableExtra(String name, Class<T> type) {
        return type.cast(extras.get(name));
    }
}
