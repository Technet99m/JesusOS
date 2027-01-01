package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserManager;
import android.util.Log;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Lets the assistant start one fixed task. The log and every decision stay on the main thread. */
public final class TaskProvider extends ContentProvider {
    private static final String TASK = ThemeScope.ENABLE;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final long TIMEOUT_MS = 2000;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Runs before the service connects, so a task still marked running died with the process. */
    @Override
    public boolean onCreate() {
        TaskLog log = log(getContext());
        log.recover();
        save(getContext(), log);
        return true;
    }

    @Override
    public Bundle call(String method, String id, Bundle extras) {
        int uid = Binder.getCallingUid();
        long caller = Binder.clearCallingIdentity();
        try {
            Context context = getContext();
            if (!Access.assistant(context, uid))
                throw new SecurityException("Only the assistant can use phone tasks");
            Bundle reply = new Bundle();
            if ("overview".equals(method) && id == null && extras == null) {
                // For the assistant's card and settings. Never the request itself.
                Bundle snapshot = new Bundle();
                String state = onMain(() -> AgentService.overview(snapshot));
                if (state != null) reply.putAll(snapshot);
                reply.putString("state", known(state));
                return reply;
            }
            if ("askRules".equals(method) && id == null && extras == null) {
                Asks.rules(context, reply);
                return reply;
            }
            if ("setAskRule".equals(method) && id != null) {
                reply.putString("state", Asks.setRule(context, id, extras) ? "saved" : "invalid");
                return reply;
            }
            if ("inspectDraft".equals(method) && id != null && ID.matcher(id).matches()) {
                reply.putString("state", DraftSession.call(method, id, extras, reply));
                return reply;
            }
            reply.putString("state", handle(context, method, id, extras));
            return reply;
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    private String handle(Context context, String method, String id, Bundle extras) {
        if (id == null || !ID.matcher(id).matches()) return "invalid";
        switch (method) {
            case "shown":
                return extras == null ? known(onMain(() -> AgentService.shown(id))) : "invalid";
            case "askShown":
                return extras == null ? known(onMain(() -> Asks.claim(id))) : "invalid";
            case "answerAsk":
                return known(onMain(() -> Asks.answer(id, extras)));
            case "rememberDraft":
            case "prepareDraft":
            case "applyDraft":
            case "undoDraft":
            case "cancelDraft":
                return DraftSession.call(method, id, extras);
            case "start":
                if (extras == null || extras.size() != 1 || !TASK.equals(extras.getString("task")))
                    return "invalid";
                // Whoever settles first decides. A timed-out start can never dispatch later.
                AtomicBoolean settled = new AtomicBoolean();
                String state = onMain(() -> start(context, id, settled));
                if (state != null) return state;
                return settled.compareAndSet(false, true) ? "unavailable" : "accepted";
            case "status":
                return known(onMain(() -> state(context, id)));
            case "cancel":
                return known(
                        onMain(
                                () -> {
                                    if ("running".equals(log(context).state(id)))
                                        AgentService.cancelTheme(id);
                                    return state(context, id);
                                }));
            default:
                return "invalid";
        }
    }

    private static String start(Context context, String id, AtomicBoolean settled) {
        TaskLog log = log(context);
        // Keep the UUID tombstone even when the bounded outcome history rolls off.
        if (saved(context).contains(id) || log.state(id) != null) return "duplicate";
        if (locked(context)) return "locked";
        if (!Access.enabled(context)) return "disabled";
        if (!AgentService.connected()) return "unavailable";
        if (AgentService.running()) return "busy";
        log.claim(id);
        if (!saved(context).edit().putBoolean(id, true).putString("log", log.save()).commit()
                || locked(context)
                || !Access.enabled(context)
                || !settled.compareAndSet(false, true)) {
            finish(context, id, "failed");
            return "unavailable";
        }
        try {
            AgentService.startTheme(id);
        } catch (RuntimeException failed) {
            Log.e("PhoneUse", "Could not start the task", failed);
            finish(context, id, "failed");
        }
        // The service may refuse without reporting an outcome.
        if (!AgentService.running()) finish(context, id, "failed");
        return "accepted";
    }

    /**
     * Records the outcome on the main thread. The first one wins and unknown IDs are ignored.
     * Anything but success or cancelled counts as failed.
     */
    static void finish(Context context, String id, String state) {
        TaskLog log = log(context);
        boolean known = "success".equals(state) || "cancelled".equals(state);
        if (log.finish(id, known ? state : "failed")) save(context, log);
    }

    private static String state(Context context, String id) {
        String state = log(context).state(id);
        return state == null ? "invalid" : state;
    }

    private static String known(String state) {
        return state == null ? "unavailable" : state;
    }

    private static boolean locked(Context context) {
        return !context.getSystemService(UserManager.class).isUserUnlocked()
                || !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    // A cancellation must stay queued even if Android is slow to finish the current action.
    // A timed-out start is separately revoked by the caller via settled.
    private String onMain(Callable<String> work) {
        FutureTask<String> task = new FutureTask<>(work);
        if (!main.post(task)) return null;
        try {
            return task.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            return null;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException failed) {
            Log.e("PhoneUse", "Could not handle the request", failed);
        }
        return null;
    }

    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("tasks", Context.MODE_PRIVATE);
    }

    private static TaskLog log(Context context) {
        return new TaskLog(saved(context).getString("log", ""));
    }

    private static boolean save(Context context, TaskLog log) {
        return saved(context).edit().putString("log", log.save()).commit();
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
