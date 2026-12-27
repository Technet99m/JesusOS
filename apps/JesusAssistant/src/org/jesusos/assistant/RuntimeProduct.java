package org.jesusos.assistant;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.UserManager;

/** Product eligibility only. Screen access and phone tasks require separate user consent. */
final class RuntimeProduct {
    private RuntimeProduct() {}

    static boolean handset() {
        return "userdebug".equals(Build.TYPE)
                && "lineage_instantnoodlep".equals(Build.PRODUCT)
                && "instantnoodlep".equals(Build.DEVICE)
                && "OnePlus".equals(Build.BRAND);
    }

    static boolean owner(Context app) {
        UserManager users = app.getSystemService(UserManager.class);
        return "userdebug".equals(Build.TYPE)
                && ("lineage_sdk_phone_x86_64".equals(Build.PRODUCT) || handset())
                && (app.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && users != null
                && users.isSystemUser()
                && users.isUserUnlocked();
    }
}
