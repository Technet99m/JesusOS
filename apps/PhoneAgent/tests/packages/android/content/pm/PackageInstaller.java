package android.content.pm;

import android.content.Intent;
import android.content.IntentSender;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Keeps every commit until the test, as the user, confirms or declines it. */
public class PackageInstaller {
    public static final String EXTRA_STATUS = "STATUS";
    public static final int STATUS_PENDING_USER_ACTION = -1,
            STATUS_SUCCESS = 0,
            STATUS_FAILURE = 1,
            STATUS_FAILURE_BLOCKED = 2,
            STATUS_FAILURE_ABORTED = 3,
            STATUS_FAILURE_INVALID = 4,
            STATUS_FAILURE_CONFLICT = 5,
            STATUS_FAILURE_STORAGE = 6,
            STATUS_FAILURE_INCOMPATIBLE = 7,
            PACKAGE_SOURCE_LOCAL_FILE = 3;
    public static final Map<Integer, Session> sessions = new TreeMap<>();
    public static IntentSender waiting;
    public static String removing;
    public static long removingVersion;
    public static int committed, removals;
    public static RuntimeException commitFailure;
    private static int next = 1;

    public static class SessionParams {
        public static final int MODE_FULL_INSTALL = 1, USER_ACTION_REQUIRED = 1;
        String name;
        boolean asks, sideloaded;

        public SessionParams(int mode) {}

        public void setAppPackageName(String name) {
            this.name = name;
        }

        public void setSize(long size) {}

        public void setInstallReason(int reason) {}

        public void setPackageSource(int source) {
            sideloaded = source == PACKAGE_SOURCE_LOCAL_FILE;
        }

        public void setRequireUserAction(int action) {
            asks = action == USER_ACTION_REQUIRED;
        }
    }

    public static class SessionInfo {
        private final int id;

        SessionInfo(int id) {
            this.id = id;
        }

        public int getSessionId() {
            return id;
        }
    }

    public static class Session implements AutoCloseable {
        public byte[] content;
        public String[] names = {};
        public final String name;
        boolean sealed;

        Session(String name) {
            this.name = name;
        }

        public OutputStream openWrite(String name, long offset, long size) {
            if (sealed) throw new SecurityException();
            names = new String[] {name};
            return new ByteArrayOutputStream() {
                @Override
                public void close() {
                    content = toByteArray();
                }
            };
        }

        public void fsync(OutputStream out) {}

        public String[] getNames() {
            return names;
        }

        public InputStream openRead(String name) {
            return new ByteArrayInputStream(content);
        }

        public void commit(IntentSender sender) {
            if (commitFailure != null) throw commitFailure;
            if (sealed) throw new SecurityException();
            sealed = true;
            committed++;
            waiting = sender;
        }

        @Override
        public void close() {}
    }

    public int createSession(SessionParams params) {
        if (!params.asks || !params.sideloaded) throw new AssertionError("silent install");
        sessions.put(next, new Session(params.name));
        return next++;
    }

    public Session openSession(int id) throws IOException {
        Session session = sessions.get(id);
        if (session == null) throw new SecurityException();
        return session;
    }

    public void abandonSession(int id) {
        if (sessions.remove(id) == null) throw new SecurityException();
    }

    public List<SessionInfo> getMySessions() {
        List<SessionInfo> all = new ArrayList<>();
        for (int id : sessions.keySet()) all.add(new SessionInfo(id));
        return all;
    }

    public void uninstall(VersionedPackage app, IntentSender sender) {
        removals++;
        removing = app.name;
        removingVersion = app.version;
        waiting = sender;
    }

    /** Android asks the app to show its confirmation. */
    public static void ask() {
        Intent screen =
                removing == null
                        ? new Intent("android.content.pm.action.CONFIRM_INSTALL")
                        : new Intent(
                                "android.intent.action.UNINSTALL_PACKAGE",
                                Uri.fromParts("package", removing, null));
        Map<String, Object> extras = new HashMap<>();
        extras.put(EXTRA_STATUS, STATUS_PENDING_USER_ACTION);
        extras.put(Intent.EXTRA_INTENT, screen);
        waiting.send(extras);
    }

    public static void tell(int status) {
        Map<String, Object> extras = new HashMap<>();
        extras.put(EXTRA_STATUS, status);
        extras.put("STATUS_MESSAGE", "private text of an app");
        waiting.send(extras);
    }

    /** The user taps Install, and Android installs the only session that is left. */
    public static void install() {
        Session session = sessions.values().iterator().next();
        sessions.clear();
        PackageManager.put(new String(session.content, StandardCharsets.UTF_8));
        tell(STATUS_SUCCESS);
    }

    /** The user taps Uninstall. Android's screen only knows the name, so any version goes. */
    public static void remove() {
        PackageManager.installed.remove(removing);
        tell(STATUS_SUCCESS);
    }
}
