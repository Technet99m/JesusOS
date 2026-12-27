package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.UserManager;

import java.util.LinkedHashMap;
import java.util.Map;

final class Access {
    static final String PRACTICE = "org.jesusos.phonepractice";
    static final String CALCULATOR = "com.android.calculator2";
    private static final String ASSISTANT = "org.jesusos.assistant";

    static boolean enabled(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        if (!"userdebug".equals(Build.TYPE)
                || !"lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                || !users.isSystemUser()
                || !users.isUserUnlocked()
                || !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked()) return false;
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

    // No open-ended package, intent or URI from the model. Only local, offline test surfaces.
    static Map<String, String> apps(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, String> apps = new LinkedHashMap<>();
        for (String name : new String[] {CALCULATOR, PRACTICE}) {
            try {
                PackageInfo pkg = pm.getPackageInfo(name, PackageManager.GET_PERMISSIONS);
                int flags = pkg.applicationInfo.flags;
                if (pm.getLaunchIntentForPackage(name) == null) continue;
                if (name.equals(CALCULATOR)) {
                    if ((flags & ApplicationInfo.FLAG_SYSTEM) != 0) apps.put(name, "Calculator");
                } else if ((flags & ApplicationInfo.FLAG_TEST_ONLY) != 0
                        && pkg.requestedPermissions == null
                        && "com.android.shell"
                                .equals(pm.getInstallSourceInfo(name).getInitiatingPackageName())) {
                    apps.put(name, "Phone Practice");
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                // Optional on a fresh image.
            }
        }
        return apps;
    }
}
