package android.content;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.os.UserManager;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** One phone. Android opens our own Activity only if {@code foreground} allows it. */
public class Context {
    public static final List<Intent> shown = new ArrayList<>();
    public static boolean foreground;
    public static File files;
    private static final PackageManager pm = new PackageManager();

    public Context getApplicationContext() {
        return this;
    }

    public PackageManager getPackageManager() {
        return pm;
    }

    public String getPackageName() {
        return "org.jesusos.phoneagent";
    }

    public File getNoBackupFilesDir() {
        return files;
    }

    public <T> T getSystemService(Class<T> type) {
        return type.cast(
                type == UserManager.class ? new UserManager() : new KeyguardManager());
    }

    public void startActivity(Intent intent) {
        if (intent.type == null) {
            if (!(this instanceof Activity)) throw new AssertionError("background start");
            shown.add(intent);
            return;
        }
        if (!foreground) {
            SystemClock.advance(5000); // No error, and nothing happens.
            return;
        }
        try {
            ((Activity) intent.type.getDeclaredConstructor().newInstance()).resume();
        } catch (ReflectiveOperationException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
