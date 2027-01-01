package org.jesusos.assistant;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** What the user can turn off in quick-chat. What the phone asks first is fixed. */
final class QuickChatSettings {
    // AssistUtils.INVOCATION_TYPE_KEY and INVOCATION_TYPE_TOUCH_GESTURE, which the SDK doesn't have.
    private static final String INVOCATION = "invocation_type";
    private static final int CORNER = 1;

    private QuickChatSettings() {}

    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("quick_chat", Context.MODE_PRIVATE);
    }

    static boolean corner(Context context) {
        return saved(context).getBoolean("corner", true);
    }

    static void corner(Context context, boolean on) {
        saved(context).edit().putBoolean("corner", on).apply();
        StatusProvider.lineChanged(context);
    }

    /** Whether this is the corner swipe and the user turned it off. Other ways still work. */
    static boolean ignored(Context context, Bundle args) {
        return args != null && args.getInt(INVOCATION) == CORNER && !corner(context);
    }

    /** The same switch {@link AskActivity} uses. Android's own permission still applies. */
    static boolean screen(Context context) {
        return ScreenCapture.authorized(context);
    }

    /** Returns false if the screen can't be read before Phone access is set up. */
    static boolean screen(Context context, boolean on) {
        SharedPreferences.Editor edit =
                context.getSharedPreferences("visual", Context.MODE_PRIVATE).edit();
        edit.putBoolean("gestures", on).commit();
        if (!on) ScreenCapture.clear();
        if (!on || ScreenCapture.authorized(context)) return true;
        edit.putBoolean("gestures", false).commit();
        return false;
    }

    static boolean rewrite(Context context) {
        return context.getPackageManager().getComponentEnabledSetting(menu(context))
                != PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    }

    static void rewrite(Context context, boolean on) {
        context.getPackageManager()
                .setComponentEnabledSetting(
                        menu(context),
                        on
                                ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
    }

    private static ComponentName menu(Context context) {
        return new ComponentName(context, RewriteActivity.class);
    }
}
