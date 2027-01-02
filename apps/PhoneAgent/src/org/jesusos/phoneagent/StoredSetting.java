package org.jesusos.phoneagent;

import android.content.ContentResolver;
import android.content.Context;
import android.os.UserManager;
import android.provider.Settings;

/** A control kept in Settings.System, which needs the Modify system settings access. */
abstract class StoredSetting implements SystemControls.Control {
    final Context context;
    private final ContentResolver resolver;
    private final UserManager users;
    private final String restriction;

    /** {@code restriction} is the device policy that blocks a change, or null. */
    StoredSetting(Context context, String restriction) {
        this.context = context;
        this.restriction = restriction;
        resolver = context.getContentResolver();
        users = context.getSystemService(UserManager.class);
    }

    @Override
    public String refusal() {
        return !Settings.System.canWrite(context)
                        || (restriction != null && users.hasUserRestriction(restriction))
                ? "denied"
                : null;
    }

    final int stored(String name) {
        try {
            return Settings.System.getInt(resolver, name);
        } catch (Settings.SettingNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }

    /** {@code absent} stands for a setting that nothing has stored yet. */
    final int stored(String name, int absent) {
        return Settings.System.getString(resolver, name) == null ? absent : stored(name);
    }

    final void store(String name, int value) {
        Settings.System.putInt(resolver, name, value);
    }
}
