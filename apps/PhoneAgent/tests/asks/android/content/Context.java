package android.content;

import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.os.PowerManager;
import android.os.UserManager;

public final class Context {
    public final UserManager users = new UserManager();
    public final PowerManager power = new PowerManager();
    public final KeyguardManager guard = new KeyguardManager();
    private final ContentResolver resolver = new ContentResolver();

    public <T> T getSystemService(Class<T> service) {
        for (Object each : new Object[] {users, power, guard})
            if (service.isInstance(each)) return service.cast(each);
        return null;
    }

    public ContentResolver getContentResolver() {
        return resolver;
    }

    public PackageManager getPackageManager() {
        return new PackageManager();
    }

    public Resources getResources() {
        return new Resources();
    }
}
