package org.jesusos.phoneagent;

import android.content.Context;
import android.content.SharedPreferences;

/** Only explicit exclusions persist. New packages still have to pass AppCatalog's checks. */
final class AppExclusions {
    private AppExclusions() {}

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("excluded_apps", Context.MODE_PRIVATE);
    }

    static boolean denied(Context context, String packageName) {
        return preferences(context).contains(packageName);
    }

    static boolean setDenied(Context context, String packageName, boolean denied) {
        SharedPreferences.Editor edit = preferences(context).edit();
        if (denied) edit.putBoolean(packageName, true);
        else edit.remove(packageName);
        boolean saved = edit.commit();
        // Even if it wasn't saved, it applies until this process ends.
        if (denied) NotificationAccess.forget(packageName);
        return saved;
    }
}
