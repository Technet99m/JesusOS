package org.jesusos.assistant;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;

/**
 * What the user can turn off in quick-chat, and the "Ask me before" rules. Phone Use keeps the
 * rules, because it is the one that stops before it acts.
 */
final class QuickChatSettings {
    static final String MESSAGE = "message", CALENDAR = "calendar", SETTINGS = "settings";

    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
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

    /** Null while Phone Use doesn't answer. Not on the main thread. */
    static Bundle rules(Context context) {
        Bundle reply = call(context, "askRules", null, null);
        return reply != null && reply.containsKey(MESSAGE) ? reply : null;
    }

    static boolean rule(Context context, String name, boolean on) {
        Bundle value = new Bundle();
        value.putBoolean("on", on);
        Bundle reply = call(context, "setAskRule", name, value);
        return reply != null && "saved".equals(reply.getString("state"));
    }

    private static Bundle call(Context context, String method, String arg, Bundle extras) {
        if (!AgentProvider.trusted(context)) return null;
        try {
            return context.getContentResolver().call(TASKS, method, arg, extras);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
