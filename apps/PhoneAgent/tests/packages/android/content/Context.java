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
    /** Happens while our own window comes to the front. */
    public static Runnable meanwhile;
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
        // Otherwise Android can bring back the task of an earlier screen instead of ours.
        int fresh = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        if ((intent.flags & fresh) != fresh) throw new AssertionError("old task");
        if (!foreground) {
            SystemClock.advance(5000); // No error, and nothing happens.
            return;
        }
        Runnable now = meanwhile;
        meanwhile = null;
        if (now != null) now.run();
        try {
            ((Activity) intent.type.getDeclaredConstructor().newInstance()).resume();
        } catch (ReflectiveOperationException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
