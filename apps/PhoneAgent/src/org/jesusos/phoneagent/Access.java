package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.LocalSocket;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.UserManager;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

final class Access {
    static final String PRACTICE = "org.jesusos.phonepractice";
    static final String PARCEL = "org.jesusos.testparcel";
    static final String CALCULATOR = "com.android.calculator2";
    static final String ASSISTANT = "org.jesusos.assistant";
    private static final int RUNTIME_UID = 5901;
    private static final Map<String, String> FIXTURES =
            Map.of(CALCULATOR, "Calculator", PRACTICE, "Phone Practice", PARCEL, "Test Parcel");

    private static native boolean runtimePeer(int fd, boolean allowDebug);

    // SO_PEERCRED is supplied by the kernel. Never let a request name its caller.
    static boolean caller(Context context, LocalSocket peer) throws IOException {
        int uid = peer.getPeerCredentials().getUid();
        return uid == RUNTIME_UID ? runtime(context, peer) : assistant(context, uid);
    }

    /** Only the local agent runtime, by its UID and the SELinux label of this very socket. */
    static boolean runtime(Context context, LocalSocket peer) throws IOException {
        if (peer.getPeerCredentials().getUid() != RUNTIME_UID) return false;
        boolean sideloaded =
                (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) == 0;
        boolean testGuest =
                "userdebug".equals(Build.TYPE)
                        && "lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                        && ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        try (ParcelFileDescriptor copy = ParcelFileDescriptor.dup(peer.getFileDescriptor())) {
            System.loadLibrary("jesus_phone_peer");
            return runtimePeer(copy.getFd(), sideloaded && testGuest);
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    static boolean assistant(Context context, int uid) {
        return signed(context, ASSISTANT, uid, false);
    }

    /** Only for verifying the foreground chat. The native app never becomes a socket caller. */
    static boolean mobile(Context context) {
        try {
            boolean testEmulator =
                    "userdebug".equals(Build.TYPE)
                            && "lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                            && "ranchu".equals(Build.HARDWARE);
            int uid = context.getPackageManager().getPackageUid(MobileChat.PACKAGE, 0);
            return context.getSystemService(UserManager.class).isUserForeground()
                    && !context.getSystemService(KeyguardManager.class).isDeviceLocked()
                    && signed(context, MobileChat.PACKAGE, uid, testEmulator);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean signed(Context context, String name, int uid, boolean allowInstalled) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info = pm.getPackageInfo(name, 0);
            String[] packages = pm.getPackagesForUid(uid);
            return info.applicationInfo.uid == uid
                    && ((info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                            || allowInstalled)
                    && info.sharedUserId == null
                    && packages != null
                    && packages.length == 1
                    && name.equals(packages[0])
                    && pm.checkSignatures(context.getPackageName(), name)
                            == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean enabled(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        if (!DevelopmentBuild.supported(
                        Build.TYPE, Build.PRODUCT, Build.DEVICE, Build.BRAND, builtIn(context))
                || !users.isSystemUser()
                || !users.isUserUnlocked()
                || !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked()) return false;
        return allowed(context);
    }

    /** The user's Phone access switch in the built-in assistant. */
    static boolean allowed(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            return pm.checkSignatures(context.getPackageName(), ASSISTANT)
                            == PackageManager.SIGNATURE_MATCH
                    && context.getContentResolver()
                            .call(
                                    Uri.parse("content://" + ASSISTANT + ".mode"),
                                    "enabled",
                                    null,
                                    null)
                            .getBoolean("enabled", false);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** The built-in product app. The lab variant and a sideloaded app keep the fixture list. */
    static boolean builtIn(Context context) {
        int flags = context.getApplicationInfo().flags;
        return "userdebug".equals(Build.TYPE)
                && (flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (flags & ApplicationInfo.FLAG_TEST_ONLY) == 0;
    }

    /** Apps a task may open. No open-ended package, intent or URI from the model. */
    static Map<String, String> apps(Context context) {
        if (builtIn(context)) return AppCatalog.list(context);
        Map<String, String> apps = new LinkedHashMap<>();
        for (String name : new String[] {CALCULATOR, PRACTICE, PARCEL}) {
            if (fixture(context, name)) apps.put(name, FIXTURES.get(name));
        }
        return apps;
    }

    /** Rechecks one app without loading the whole list. Null if a task may not open it. */
    static Intent launch(Context context, String name) {
        if (name == null) return null;
        if (builtIn(context)) return AppCatalog.launch(context, name);
        return fixture(context, name)
                ? context.getPackageManager().getLaunchIntentForPackage(name)
                : null;
    }

    private static boolean fixture(Context context, String name) {
        if (!FIXTURES.containsKey(name)) return false;
        PackageManager pm = context.getPackageManager();
        try {
            PackageInfo pkg = pm.getPackageInfo(name, PackageManager.GET_PERMISSIONS);
            int flags = pkg.applicationInfo.flags;
            if (pm.getLaunchIntentForPackage(name) == null) return false;
            if (name.equals(CALCULATOR)) return (flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            return (flags & ApplicationInfo.FLAG_TEST_ONLY) != 0
                    && pkg.requestedPermissions == null
                    && "com.android.shell"
                            .equals(pm.getInstallSourceInfo(name).getInitiatingPackageName());
        } catch (PackageManager.NameNotFoundException optional) {
            return false;
        }
    }
}
