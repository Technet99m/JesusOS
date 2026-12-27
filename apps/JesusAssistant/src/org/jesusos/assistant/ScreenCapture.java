package org.jesusos.assistant;

import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.app.voiceinteraction.VoiceInteractionManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;

/**
 * Hands one screenshot of the foreground app from the assistant gesture to {@link AskActivity}. It
 * exists only in this process's memory and is dropped after 10 seconds.
 */
final class ScreenCapture {
    // Fixed diagnostic stages only. No component, activity arguments, pixels or URLs.
    static volatile String stage = "idle";

    private static final int MAX_SOURCE = 300;
    private static final int MAX_LABEL = 60;
    private static final long LIFETIME_MS = 10_000;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable EXPIRE = ScreenCapture::clear;

    private static Context context;
    private static Bitmap bitmap;
    private static String pendingSource = "";
    private static String takenSource = "";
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
        String name = pendingSource;
        bitmap = null;
        clear();
        if (valid) {
            takenSource = name;
            return result;
        }
        if (result != null) result.recycle();
        return null;
    }

    /**
     * "Label (package)" for the screenshot the last {@link #take} returned, or empty if it returned
     * none. The app chooses its label, so treat it as untrusted text.
     */
    static synchronized String source() {
        return takenSource;
    }

    /** Takes ownership of a screenshot the session confirmed shows only this package. */
    static synchronized boolean put(Context source, Bitmap screenshot, String packageName) {
        clear();
        String name = describe(source, packageName);
        if (name.isEmpty() || !authorized(source)) {
            screenshot.recycle();
            return false;
        }
        context = source.getApplicationContext();
        bitmap = screenshot;
        pendingSource = name;
        deadline = SystemClock.elapsedRealtime() + LIFETIME_MS;
        HANDLER.postDelayed(EXPIRE, LIFETIME_MS);
        return true;
    }

    static synchronized void clear() {
        HANDLER.removeCallbacks(EXPIRE);
        if (bitmap != null) bitmap.recycle();
        bitmap = null;
        context = null;
        pendingSource = "";
        takenSource = "";
    }

    /** Returns an empty string if the package name is malformed or too long to show in full. */
    private static String describe(Context context, String packageName) {
        if (packageName == null
                || packageName.length() > MAX_SOURCE - MAX_LABEL - 3
                || !packageName.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) return "";
        String label = "";
        try {
            PackageManager packages = context.getPackageManager();
            label =
                    cleanLabel(
                            packages.getApplicationLabel(
                                    packages.getApplicationInfo(
                                            packageName,
                                            PackageManager.ApplicationInfoFlags.of(0))));
        } catch (PackageManager.NameNotFoundException e) {
            // Android hides apps this one can't query. The system still supplied the package name.
        }
        return (label.isEmpty() ? packageName : label) + " (" + packageName + ")";
    }

    /** Keeps one short line of visible text, without brackets that could imitate a package. */
    private static String cleanLabel(CharSequence label) {
        StringBuilder out = new StringBuilder();
        boolean visible = false;
        boolean space = false;
        String text = label == null ? "" : label.toString();
        for (int i = 0, c; i < text.length(); i += Character.charCount(c)) {
            c = text.codePointAt(i);
            int type = Character.getType(c);
            if (Character.isWhitespace(c)
                    || Character.isSpaceChar(c)
                    || type == Character.CONTROL
                    || type == Character.START_PUNCTUATION
                    || type == Character.END_PUNCTUATION
                    || blank(c)) {
                space = true;
                continue;
            }
            if (type == Character.FORMAT
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED) continue;
            boolean gap = space && out.length() > 0;
            if (out.length() + (gap ? 1 : 0) + Character.charCount(c) > MAX_LABEL) break;
            if (gap) out.append(' ');
            space = false;
            out.appendCodePoint(c);
            visible |= type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK;
        }
        return visible ? out.toString() : "";
    }

    /** Letters and symbols that draw nothing. */
    private static boolean blank(int c) {
        return c == 0x115F || c == 0x1160 || c == 0x2800 || c == 0x3164 || c == 0xFFA0;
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
