package org.jesusos.phoneagent;

import android.content.Context;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * APKs that wait for a decision. Each one sits in an install session that only Android and this app
 * can touch, so the file the agent sent can no longer change. Nothing here installs anything.
 */
final class ApkStage {
    static final long MAX_BYTES = 512L << 20;
    static final long LIFE_MS = 30 * 60_000;
    private static final int MAX_STAGES = 4;
    private static final String PREFIX = "stage-", PART = "base.apk";
    private static final Map<String, Staged> stages = new HashMap<>();

    static final class Staged {
        final String id = UUID.randomUUID().toString();
        final long ends = SystemClock.elapsedRealtime() + LIFE_MS;
        final int session;
        final String file, sha256;
        final long size;
        final AppFacts app;

        private Staged(int session, String file, String sha256, long size, AppFacts app) {
            this.session = session;
            this.file = file;
            this.sha256 = sha256;
            this.size = size;
            this.app = app;
        }
    }

    private ApkStage() {}

    /** After a restart no approval or stage is valid any more, so nothing of it may remain. */
    static synchronized void reset(Context context) {
        stages.clear();
        File[] left = context.getNoBackupFilesDir().listFiles();
        if (left != null)
            for (File file : left) if (file.getName().startsWith(PREFIX)) delete(file);
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions())
            abandon(context, old.getSessionId());
    }

    /** Copies exactly {@code size} bytes, checks them and has Android read the result. */
    static Staged add(Context context, String file, long size, String sha256, Upload.Source from)
            throws IOException, Refusal {
        if (size <= 0 || size > MAX_BYTES) throw new Refusal("too_large");
        synchronized (ApkStage.class) {
            if (stages.size() >= MAX_STAGES) throw new Refusal("busy");
        }
        File copy = new File(context.getNoBackupFilesDir(), PREFIX + UUID.randomUUID() + ".apk");
        // The copy and the session exist side by side for a moment.
        if (context.getNoBackupFilesDir().getUsableSpace() < 2 * size + (64L << 20))
            throw new Refusal("storage");
        try {
            try (OutputStream out = new FileOutputStream(copy)) {
                if (!copy(from.open(), out, size).equals(sha256)) throw new Refusal("damaged");
            }
            PackageManager pm = context.getPackageManager();
            AppFacts app = AppFacts.archive(pm, copy.getPath());
            if (app == null) throw new Refusal("invalid_app");
            if (app.minSdk > Build.VERSION.SDK_INT) throw new Refusal("incompatible");
            int session = session(pm.getPackageInstaller(), app.name, size);
            boolean kept = false;
            try {
                fill(pm.getPackageInstaller(), session, copy, size, sha256);
                Staged staged = new Staged(session, file, sha256, size, app);
                synchronized (ApkStage.class) {
                    if (stages.size() >= MAX_STAGES) throw new Refusal("busy");
                    stages.put(staged.id, staged);
                }
                kept = true;
                new Handler(Looper.getMainLooper())
                        .postDelayed(() -> discard(context, staged.id), LIFE_MS);
                return staged;
            } finally {
                if (!kept) abandon(context, session);
            }
        } finally {
            delete(copy);
        }
    }

    private static int session(PackageInstaller installer, String name, long size)
            throws IOException {
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(name);
        params.setSize(size);
        params.setInstallReason(PackageManager.INSTALL_REASON_USER);
        // Android treats the app as sideloaded and restricts its access to sensitive settings.
        params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE);
        // Android's own confirmation stays, also for updates it would allow silently.
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        return installer.createSession(params);
    }

    private static void fill(
            PackageInstaller installer, int id, File copy, long size, String sha256)
            throws IOException, Refusal {
        try (PackageInstaller.Session session = installer.openSession(id);
                InputStream from = new FileInputStream(copy);
                OutputStream to = session.openWrite(PART, 0, size)) {
            if (!copy(from, to, size).equals(sha256)) throw new Refusal("damaged");
            session.fsync(to);
        }
    }

    static synchronized Staged find(String id) {
        Staged staged = stages.get(id);
        return staged == null || SystemClock.elapsedRealtime() >= staged.ends ? null : staged;
    }

    /** Hands the stage over once. Nobody can install or discard it again after this. */
    static synchronized Staged take(String id) {
        Staged staged = find(id);
        if (staged != null) stages.remove(id);
        return staged;
    }

    static void discard(Context context, String id) {
        Staged staged;
        synchronized (ApkStage.class) {
            staged = stages.remove(id);
        }
        if (staged != null) abandon(context, staged.session);
    }

    /** Reads the bytes back that Android is about to install. */
    static boolean intact(PackageInstaller.Session session, Staged staged) throws IOException {
        String[] parts = session.getNames();
        if (parts.length != 1 || !PART.equals(parts[0])) return false;
        try (InputStream in = session.openRead(PART)) {
            return copy(in, OutputStream.nullOutputStream(), staged.size).equals(staged.sha256)
                    && in.read() < 0;
        }
    }

    static void abandon(Context context, int session) {
        try {
            context.getPackageManager().getPackageInstaller().abandonSession(session);
        } catch (RuntimeException over) {
            // Android already finished or removed it.
        }
    }

    private static String copy(InputStream in, OutputStream out, long size) throws IOException {
        MessageDigest digest = AppFacts.sha256();
        byte[] buffer = new byte[64 << 10];
        for (long left = size; left > 0; ) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (read < 0) throw new EOFException();
            digest.update(buffer, 0, read);
            out.write(buffer, 0, read);
            left -= read;
        }
        return AppFacts.hex(digest.digest());
    }

    private static void delete(File file) {
        if (!file.delete() && file.exists()) file.deleteOnExit();
    }
}
