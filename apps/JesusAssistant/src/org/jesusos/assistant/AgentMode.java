package org.jesusos.assistant;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.UserManager;
import android.service.voice.VoiceInteractionService;

/**
 * The saved agent mode choice on the disposable userdebug emulator. It is off until the user taps
 * Enable in {@link AgentSetupActivity}. The choice is kept per Android user and survives a reboot.
 * Every other build reports it as unavailable and off.
 */
final class AgentMode {
    /** Sent only to this package, after the choice is saved as off. Has no extras. */
    static final String ACTION_STOP = "org.jesusos.assistant.STOP_AGENT";

    // Absent until the user decides.
    private static final String ENABLED = "enabled";

    private AgentMode() {}

    /** Whether this is the test image's built-in assistant. Unlike available, ignores the lock. */
    static boolean supported(Context context) {
        return Build.VERSION.SDK_INT >= 37
                && ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE))
                && (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && LinkedOutbox.available(context);
    }

    /** Whether agent mode can be used right now. False while the phone is locked or asleep. */
    static boolean available(Context context) {
        return supported(context) && ScreenCapture.allowed(context);
    }

    /**
     * Whether the user chose Enable and the phone is unlocked. Android may still need setup, so
     * check {@link #ready} before capturing.
     */
    static boolean enabled(Context context) {
        return available(context) && saved(context);
    }

    /** Whether the user has answered at all. Also false wherever agent mode is unsupported. */
    static boolean decided(Context context) {
        return supported(context) && preferences(context).contains(ENABLED);
    }

    /** Whether agent mode is enabled and Android lets the assistant gesture read the screen. */
    static boolean ready(Context context) {
        return enabled(context) && assistantActive(context) && ScreenCapture.authorized(context);
    }

    /** Opens the setup screen. Returns false without opening anything if it is unavailable. */
    static boolean launch(Context context) {
        if (!available(context)) return false;
        Intent intent =
                new Intent(context, AgentSetupActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
        return true;
    }

    /**
     * Turns agent mode and gesture screenshots off, then tells this app to stop. The stop is always
     * sent. Returns false if the choice may not survive a reboot.
     */
    static boolean disable(Context context) {
        boolean stored = true;
        try {
            // Credential storage can't be opened before the first unlock.
            if (context.getSystemService(UserManager.class).isUserUnlocked()) {
                stored = preferences(context).edit().putBoolean(ENABLED, false).commit();
                if (supported(context)) {
                    stored &= gestures(context, false);
                    service(context, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
                }
            } else {
                stored = false;
            }
        } finally {
            ScreenCapture.clear();
            AskActivity.cancelAgentRequest();
            context.sendBroadcast(new Intent(ACTION_STOP).setPackage(AgentProvider.CONTROLLER));
            context.sendBroadcast(new Intent(ACTION_STOP).setPackage(context.getPackageName()));
        }
        return stored;
    }

    /** Only for a tap in {@link AgentSetupActivity}. Never changes the assistant or its access. */
    static boolean enable(Context context) {
        if (!available(context)) return false;
        if (!gestures(context, true)
                || !preferences(context).edit().putBoolean(ENABLED, true).commit()) {
            disable(context);
            return false;
        }
        service(context, PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
        return true;
    }

    /** The saved choice, even while the phone is locked. */
    static boolean saved(Context context) {
        return supported(context) && preferences(context).getBoolean(ENABLED, false);
    }

    static boolean roleHeld(Context context) {
        RoleManager roles = context.getSystemService(RoleManager.class);
        return roles != null && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT);
    }

    /**
     * Android picks the voice service only when the role changes hands. If this app already had the
     * role when the service was enabled, the gesture still opens the text panel.
     */
    static boolean assistantActive(Context context) {
        ComponentName service = new ComponentName(context, JesusVoiceService.class);
        return roleHeld(context)
                && context.getPackageManager().getComponentEnabledSetting(service)
                        == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                && VoiceInteractionService.isActiveService(context, service);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("agent", Context.MODE_PRIVATE);
    }

    /** The same switch {@link AskActivity} uses, which {@link ScreenCapture} checks. */
    private static boolean gestures(Context context, boolean on) {
        return context.getSharedPreferences("visual", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("gestures", on)
                .commit();
    }

    private static void service(Context context, int state) {
        if (decided(context)) {
            context.getPackageManager()
                    .setComponentEnabledSetting(
                            new ComponentName(context, context.getPackageName() + ".FirstBoot"),
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP);
        }
        ComponentName service = new ComponentName(context, JesusVoiceService.class);
        PackageManager packages = context.getPackageManager();
        if (packages.getComponentEnabledSetting(service) != state) {
            packages.setComponentEnabledSetting(service, state, PackageManager.DONT_KILL_APP);
        }
    }
}
