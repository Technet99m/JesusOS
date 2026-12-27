package org.jesusos.assistant;

import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.app.voiceinteraction.VoiceInteractionManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;

/**
 * Hands one screenshot of Jelly from the assistant gesture to {@link VisualActivity}. It exists
 * only in this process's memory and is dropped after 10 seconds.
 */
final class ScreenCapture {
    static final String JELLY = "org.lineageos.jelly";
    // Fixed diagnostic stages only. No component, activity arguments, pixels or URLs.
    static volatile String stage = "idle";

    private static final long LIFETIME_MS = 10_000;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable EXPIRE = ScreenCapture::clear;

    private static Context context;
    private static Bitmap bitmap;
    private static long deadline;

    private ScreenCapture() {}

    /**
     * Returns the screenshot once, or null if there is none, it expired or the phone is locked. The
     * caller owns it. It may be an immutable hardware bitmap, so copy it before reading pixels.
     */
    static synchronized Bitmap take() {
        Bitmap result = bitmap;
        boolean valid =
                result != null && SystemClock.elapsedRealtime() < deadline && authorized(context);
        bitmap = null;
        clear();
        if (valid) return result;
        if (result != null) result.recycle();
        return null;
    }

    /** Takes ownership of a screenshot the session confirmed was Jelly. */
    static synchronized boolean put(Context source, Bitmap screenshot) {
        clear();
        if (!authorized(source)) {
            screenshot.recycle();
            return false;
        }
        context = source.getApplicationContext();
        bitmap = screenshot;
        deadline = SystemClock.elapsedRealtime() + LIFETIME_MS;
        HANDLER.postDelayed(EXPIRE, LIFETIME_MS);
        return true;
    }

    static synchronized void clear() {
        HANDLER.removeCallbacks(EXPIRE);
        if (bitmap != null) bitmap.recycle();
        bitmap = null;
        context = null;
    }

    static boolean optedIn(Context context) {
        return context.getSharedPreferences("visual", Context.MODE_PRIVATE)
                .getBoolean("gestures", false);
    }

    static boolean authorized(Context context) {
        if (!allowed(context)
                || !optedIn(context)
                || Build.VERSION.SDK_INT < 37
                || !context.getSystemService(RoleManager.class)
                        .isRoleHeld(RoleManager.ROLE_ASSISTANT)) return false;
        VoiceInteractionManager manager = context.getSystemService(VoiceInteractionManager.class);
        return manager != null && manager.canReadScreenContext();
    }

    /** Whether this is the unlocked userdebug emulator with no other profile. */
    static boolean allowed(Context context) {
        return LinkedOutbox.available(context)
                && context.getSystemService(UserManager.class).getUserProfiles().size() == 1
                && unlocked(context);
    }

    static boolean unlocked(Context context) {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        return !lock.isDeviceLocked()
                && !lock.isKeyguardLocked()
                && context.getSystemService(PowerManager.class).isInteractive()
                && context.getSystemService(UserManager.class).isUserUnlocked();
    }
}
