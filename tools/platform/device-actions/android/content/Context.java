package android.content;

import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.os.PowerManager;
import android.os.UserManager;

/** Only what the broker, its endpoint and the question may use. */
public class Context {
    public ContentResolver getContentResolver() {
        return new ContentResolver();
    }

    public PackageManager getPackageManager() {
        throw new IllegalStateException();
    }

    public Resources getResources() {
        throw new IllegalStateException();
    }

    public <T> T getSystemService(Class<T> type) {
        if (type == KeyguardManager.class) return type.cast(new KeyguardManager());
        if (type == PowerManager.class) return type.cast(new PowerManager());
        if (type == UserManager.class) return type.cast(new UserManager());
        throw new IllegalArgumentException(type.getName());
    }
}
