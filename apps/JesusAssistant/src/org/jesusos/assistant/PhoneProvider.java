package org.jesusos.assistant;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Runs the local agent for a task the user started in the phone controller. The controller's open
 * call keeps this process alive. Each ID runs at most once and only its state is returned.
 */
public final class PhoneProvider extends ContentProvider {
    private static final Pattern ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final int RUNTIME = 5901;
    private static final int TIMEOUT_MS = 290000;
    private static final int MAX_USED = 256;

    private final Object lock = new Object();
    // Guarded by lock. Also holds IDs cancelled before their start arrived.
    private final LinkedHashSet<String> used = new LinkedHashSet<>();
    private Run current;

    private static final class Run {
        final String id;
        boolean cancelled;
        LocalSocket socket;

        Run(String id) {
            this.id = id;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String id, Bundle extras) {
        Context context = getContext();
        int uid = Binder.getCallingUid();
        if (!AgentProvider.CONTROLLER.equals(getCallingPackage())
                || !android.os.Process.myUserHandle().equals(Binder.getCallingUserHandle()))
            throw new SecurityException("Only the phone controller can run phone tasks");
        long caller = Binder.clearCallingIdentity();
        try {
            if (!controller(context, uid))
                throw new SecurityException("Only the phone controller can run phone tasks");
            String state = "invalid";
            if (id != null && ID.matcher(id).matches() && extras == null) {
                if ("start".equals(method)) state = start(context, id, "manual");
                else if ("theme".equals(method)) state = start(context, id, "phone");
                else if ("cancel".equals(method)) state = cancel(id);
            }
            Bundle reply = new Bundle();
            reply.putString("state", state);
            return reply;
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    /** The built-in controller, alone in its UID and signed with this app's key. */
    private static boolean controller(Context context, int uid) {
        try {
            PackageManager packages = context.getPackageManager();
            PackageInfo info = packages.getPackageInfo(AgentProvider.CONTROLLER, 0);
            String[] names = packages.getPackagesForUid(uid);
            return info.applicationInfo.uid == uid
                    && (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && info.sharedUserId == null
                    && names != null
                    && names.length == 1
                    && AgentProvider.CONTROLLER.equals(names[0])
                    && AgentProvider.trusted(context);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean active(Context context) {
        return AgentMode.enabled(context)
                && context.getSystemService(UserManager.class).isUserForeground();
    }

    private String start(Context context, String id, String operation) {
        if (!active(context)) return "unavailable";
        Run run = new Run(id);
        synchronized (lock) {
            // A stopped request only needs a moment to leave its socket.
            long end = SystemClock.elapsedRealtime() + 2000;
            while (current != null && current.cancelled) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try {
                    lock.wait(left);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return "failed";
                }
            }
            if (used.contains(id)) return "invalid";
            if (current != null) return "busy";
            use(id);
            current = run;
        }
        long began = SystemClock.elapsedRealtime();
        try {
            String state = exchange(context, run, operation);
            return cancelled(run) ? "cancelled" : state;
        } catch (Exception failed) {
            // Never log or return a runtime exception. An uncertain request is not repeated.
            if (cancelled(run)) return "cancelled";
            // LocalSocket reports a read timeout as a plain IOException.
            return SystemClock.elapsedRealtime() - began >= TIMEOUT_MS ? "timeout" : "unavailable";
        } finally {
            synchronized (lock) {
                current = null;
                lock.notifyAll();
            }
        }
    }

    private String exchange(Context context, Run run, String operation) throws Exception {
        byte[] request =
                (new JSONObject().put("operation", operation).put("threadId", run.id) + "\n")
                        .getBytes(StandardCharsets.UTF_8);
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(
                    new LocalSocketAddress(
                            "org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT));
            if (socket.getPeerCredentials().getUid() != RUNTIME || !active(context))
                throw new IOException();
            socket.setSoTimeout(TIMEOUT_MS);
            synchronized (lock) {
                // From here cancel() can reach the socket. Before this, nothing was sent.
                if (run.cancelled) throw new IOException();
                run.socket = socket;
            }
            try {
                socket.getOutputStream().write(request);
                return state(T3Runtime.read(socket.getInputStream()));
            } finally {
                synchronized (lock) {
                    run.socket = null;
                }
            }
        }
    }

    private static String state(JSONObject reply) {
        if (reply.has("error"))
            return "busy".equals(reply.optString("error")) ? "busy" : "unavailable";
        String state = reply.optString("state");
        switch (state) {
            case "signed_out":
            case "timeout":
            case "unsupported":
            case "unavailable":
            case "finished":
            case "busy":
            case "invalid":
            case "failed":
                return state;
            default:
                return "failed";
        }
    }

    private String cancel(String id) {
        synchronized (lock) {
            use(id);
            if (current != null && current.id.equals(id)) {
                current.cancelled = true;
                LocalSocket socket = current.socket;
                if (socket != null) {
                    // Closing would not wake the reader. The runtime stops when it sees the end
                    // of our output, and the reader then closes the socket.
                    try {
                        socket.shutdownOutput();
                    } catch (IOException ignored) {
                    }
                    try {
                        socket.shutdownInput();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        return "cancelled";
    }

    private boolean cancelled(Run run) {
        synchronized (lock) {
            return run.cancelled;
        }
    }

    // Call with lock held.
    private void use(String id) {
        if (used.add(id) && used.size() > MAX_USED) used.remove(used.iterator().next());
    }

    @Override
    public Cursor query(
            Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
