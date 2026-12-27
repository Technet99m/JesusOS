package org.jesusos.assistant;

import android.app.ActivityManager;
import android.app.voiceinteraction.VoiceInteractionManager;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import java.time.Instant;

/**
 * A short, fixed report of device state for a developer. It has no request, screen or app content,
 * no identifiers and no logs, and making it sends nothing.
 */
final class AgentDiagnostics {
    private static final int MAX_VALUE = 64;

    private AgentDiagnostics() {}

    /**
     * Ten "Name: value" lines, or empty unless {@link AgentMode} is on and the phone is the
     * unlocked userdebug emulator.
     */
    static String report(Context context) {
        if (!AgentMode.enabled(context) || !ScreenCapture.allowed(context)) return "";
        boolean assistant = AgentMode.roleHeld(context);
        String text =
                "Android: "
                        + value(Build.VERSION.RELEASE)
                        + " (SDK "
                        + Build.VERSION.SDK_INT
                        + ")\nBuild: "
                        // The fingerprint and incremental version may name whoever built it.
                        + value(Build.ID)
                        + " "
                        + value(Build.TYPE)
                        + "\nBuilt: "
                        + Instant.ofEpochMilli(Build.TIME)
                        + "\nAssistant role: "
                        + (assistant ? "held" : "not held")
                        // Android can keep the old service after this app enables its own.
                        + "\nVoice service: "
                        + (AgentMode.assistantActive(context) ? "active" : "inactive")
                        + "\nScreen access: "
                        + screenAccess(context, assistant)
                        + "\nLast gesture: "
                        + stage(ScreenCapture.stage)
                        + "\nRequest: "
                        + AskOutbox.hostStatus(context)
                        + "\nLow memory: "
                        + lowMemory(context)
                        // The network state itself needs a permission this app doesn't have.
                        + "\nAirplane mode: "
                        + airplaneMode(context);
        // Stopping the mode or locking the phone meanwhile also withholds the report.
        return AgentMode.enabled(context) && ScreenCapture.allowed(context) ? text : "";
    }

    /** Android's own grant, and separately whether the user turned on the gesture here. */
    private static String screenAccess(Context context, boolean assistant) {
        String gesture = ScreenCapture.optedIn(context) ? ", gesture on" : ", gesture off";
        if (Build.VERSION.SDK_INT < 37) return "unsupported" + gesture;
        if (!assistant) return "not granted" + gesture;
        VoiceInteractionManager manager = context.getSystemService(VoiceInteractionManager.class);
        if (manager == null) return "unavailable" + gesture;
        return (manager.canReadScreenContext() ? "granted" : "not granted") + gesture;
    }

    /** Only the stages {@link JesusVoiceSession} sets, so nothing else can reach the report. */
    private static String stage(String stage) {
        if (stage == null) return "unknown";
        switch (stage) {
            case "idle":
            case "gesture":
            case "context":
            case "foreground":
            case "callbacks":
            case "activity":
            case "screenshot":
            case "unavailable":
            case "identity":
            case "ready":
                return stage;
            default:
                return "unknown";
        }
    }

    private static String lowMemory(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return "unknown";
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        return memory.lowMemory ? "yes" : "no";
    }

    private static String airplaneMode(Context context) {
        int mode =
                Settings.Global.getInt(
                        context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, -1);
        return mode == 1 ? "on" : mode == 0 ? "off" : "unknown";
    }

    /** A build property as one short word. */
    private static String value(String property) {
        return property != null
                        && property.length() <= MAX_VALUE
                        && property.matches("[A-Za-z0-9._-]+")
                ? property
                : "unknown";
    }
}
