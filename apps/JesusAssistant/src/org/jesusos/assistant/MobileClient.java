package org.jesusos.assistant;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.UserManager;

/** Both directions of the handoff are restricted to one signed package in the active owner. */
final class MobileClient {
    static final String PACKAGE = "org.jesusos.mobile";
    static final String PERMISSION = "org.jesusos.assistant.permission.MOBILE";
    private static final ComponentName MAIN =
            new ComponentName(PACKAGE, "com.t3tools.t3code.preview.MainActivity");

    private MobileClient() {}

    static boolean unlocked(Context context) {
        return RuntimeProduct.owner(context)
                && context.getSystemService(UserManager.class).isUserForeground()
                && ScreenCapture.unlocked(context);
    }

    static boolean trusted(Context context, int uid) {
        try {
            PackageManager packages = context.getPackageManager();
            PackageInfo info = packages.getPackageInfo(PACKAGE, 0);
            String[] names = packages.getPackagesForUid(uid);
            return info.applicationInfo.uid == uid
                    && ((info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                            || ProviderLoginSession.testEmulator())
                    && info.sharedUserId == null
                    && names != null
                    && names.length == 1
                    && PACKAGE.equals(names[0])
                    && packages.checkSignatures(context.getPackageName(), PACKAGE)
                            == PackageManager.SIGNATURE_MATCH
                    && unlocked(context);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean available(Context context) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 34) return false;
            ActivityInfo activity = context.getPackageManager().getActivityInfo(MAIN, 0);
            return activity.exported
                    && PERMISSION.equals(activity.permission)
                    && trusted(context, activity.applicationInfo.uid);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    /** The path, if present, came from an in-process handoff. Never copy a launch intent. */
    static boolean open(Activity source, String path) {
        if (!available(source)) return false;
        Intent intent = new Intent(Intent.ACTION_MAIN).setComponent(MAIN);
        if (path != null) {
            if (ChatRoute.thread("", path).isEmpty()) return false;
            int split = path.indexOf('/');
            intent.putExtra("environmentId", path.substring(0, split));
            intent.putExtra("threadId", path.substring(split + 1));
        }
        try {
            source.startActivity(
                    intent, ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            return true;
        } catch (RuntimeException unavailable) {
            // The package can be removed, disabled or replaced after the check.
            return false;
        }
    }
}
