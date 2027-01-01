package android.content;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.os.UserManager;

public class Context {
    public static final int MODE_PRIVATE = 0;
    private static final SharedPreferences SAVED = new SharedPreferences();

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return SAVED;
    }

    public String getPackageName() {
        return "org.jesusos.phoneagent";
    }

    public PackageManager getPackageManager() {
        return new PackageManager();
    }

    public <T> T getSystemService(Class<T> type) {
        if (type == KeyguardManager.class) return type.cast(new KeyguardManager());
        if (type == NotificationManager.class) return type.cast(new NotificationManager());
        return type.cast(new UserManager());
    }
}
