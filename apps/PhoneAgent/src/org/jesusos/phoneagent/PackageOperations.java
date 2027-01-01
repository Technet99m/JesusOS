package org.jesusos.phoneagent;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.VersionedPackage;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Approved installs and removals on their way through Android. Android asks the user once more and
 * answers later. A success counts only after the package manager shows it.
 */
final class PackageOperations {
    static final long LIMIT_MS = 5 * 60_000;
    private static final int MAX_KEPT = 50;
    private static final Map<String, Operation> operations = new LinkedHashMap<>();

    private static final class Operation {
        final String id = UUID.randomUUID().toString();
        final AppFacts target, before;
        final int session; // -1 for a removal.
        String state = "pending";
        boolean over;

        Operation(AppFacts target, AppFacts before, int session) {
            this.target = target;
            this.before = before;
            this.session = session;
        }

        void end(String state) {
            this.state = state;
            over = true;
        }
    }

    private PackageOperations() {}

    /** One at a time, so that two of Android's questions never cover each other. */
    static synchronized boolean busy() {
        for (Operation one : operations.values()) if (!one.over) return true;
        return false;
    }

    /** Takes over a stage that the user approved. {@code before} is what it replaces, or null. */
    static JSONObject install(Context context, String stage, AppFacts before) throws Refusal {
        if (busy()) throw new Refusal("busy");
        ApkStage.Staged staged = ApkStage.take(stage);
        if (staged == null) throw new Refusal("expired");
        Operation mine = new Operation(staged.app, before, staged.session);
        boolean sent = false, committed = false;
        try (PackageInstaller.Session session =
                context.getPackageManager()
                        .getPackageInstaller()
                        .openSession(staged.session)) {
            if (!ApkStage.intact(session, staged)) throw new Refusal("damaged");
            same(context, staged.app.name, before);
            start(context, mine);
            sent = true;
            session.commit(sender(context, mine));
            committed = true;
        } catch (IOException | RuntimeException failed) {
            if (sent) {
                // Nothing may be left that could still install it.
                finish(mine, "unverified");
                throw new IllegalStateException();
            }
            throw new Refusal("unavailable");
        } finally {
            if (!committed) ApkStage.abandon(context, staged.session);
        }
        return describe(mine);
    }

    static JSONObject uninstall(Context context, AppFacts app) throws Refusal {
        if (busy()) throw new Refusal("busy");
        same(context, app.name, app);
        Operation mine = new Operation(app, app, -1);
        start(context, mine);
        try {
            context.getPackageManager()
                    .getPackageInstaller()
                    .uninstall(new VersionedPackage(app.name, app.version), sender(context, mine));
        } catch (RuntimeException failed) {
            finish(mine, "unverified");
            throw failed;
        }
        return describe(mine);
    }

    /** Null if there is no such operation, or it is from before a restart. */
    static synchronized JSONObject status(String id) {
        Operation found = operations.get(id);
        return found == null ? null : describe(found);
    }

    private static void same(Context context, String name, AppFacts before) throws Refusal {
        if (!unchanged(context, name, before)) throw new Refusal("changed");
    }

    private static boolean unchanged(Context context, String name, AppFacts before) {
        AppFacts now = AppFacts.installed(context.getPackageManager(), name);
        return AppFacts.state(now).equals(AppFacts.state(before));
    }

    private static synchronized void start(Context context, Operation mine) throws Refusal {
        if (busy()) throw new Refusal("busy");
        if (operations.size() >= MAX_KEPT)
            operations.remove(operations.keySet().iterator().next());
        operations.put(mine.id, mine);
        new Handler(Looper.getMainLooper())
                .postDelayed(
                        () -> {
                            if (finish(mine, "expired")) abandon(context, mine);
                        },
                        LIMIT_MS);
    }

    private static synchronized boolean finish(Operation mine, String state) {
        if (mine.over) return false;
        mine.end(state);
        return true;
    }

    private static void abandon(Context context, Operation mine) {
        if (mine.session >= 0) ApkStage.abandon(context, mine.session);
    }

    private static IntentSender sender(Context context, Operation mine) {
        // Android adds its answer to the intent, so it has to stay mutable. It names one class here.
        Intent intent = new Intent(context, PackageResult.class).setIdentifier(mine.id);
        return PendingIntent.getBroadcast(
                        context,
                        0,
                        intent,
                        PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                .getIntentSender();
    }

    /** Main thread. Never uses Android's message, which can contain text of the app. */
    static void result(Context context, Intent intent) {
        Operation mine;
        synchronized (PackageOperations.class) {
            mine = operations.get(intent.getIdentifier());
        }
        if (mine == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            // Also after the time limit: the user can confirm in the same moment.
            String state = verified(context, mine);
            synchronized (PackageOperations.class) {
                mine.end(state);
            }
            return;
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            confirm(context, mine, intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class));
            return;
        }
        finish(mine, failure(status));
    }

    private static void confirm(Context context, Operation mine, Intent question) {
        synchronized (PackageOperations.class) {
            if (mine.over) return;
        }
        ResolveInfo screen =
                question == null
                        ? null
                        : context.getPackageManager()
                                .resolveActivity(question, PackageManager.MATCH_SYSTEM_ONLY);
        if (screen == null || screen.activityInfo == null) {
            if (finish(mine, "unavailable")) abandon(context, mine);
            return;
        }
        // Another app can offer a screen for the same action, so name Android's.
        question.setComponent(
                new ComponentName(screen.activityInfo.packageName, screen.activityInfo.name));
        // Android's removal screen only gets the name, so this is the last look at the version.
        boolean[] changed = {false};
        ForegroundStart.open(
                        context,
                        question,
                        () -> {
                            changed[0] = !unchanged(context, mine.target.name, mine.before);
                            return !changed[0];
                        })
                .thenAccept(
                        opened -> {
                            if (!opened) {
                                if (finish(mine, changed[0] ? "changed" : "unavailable"))
                                    abandon(context, mine);
                                return;
                            }
                            synchronized (PackageOperations.class) {
                                if (!mine.over) mine.state = "confirming";
                            }
                        });
    }

    private static String verified(Context context, Operation mine) {
        AppFacts now = AppFacts.installed(context.getPackageManager(), mine.target.name);
        if (mine.session < 0) return now == null ? "removed" : "unverified";
        if (now == null
                || now.version != mine.target.version
                || !now.signers.equals(mine.target.signers)) return "unverified";
        // An app without an icon is only visible to us now that we installed it.
        return mine.before != null || now.updated > now.installed ? "updated" : "installed";
    }

    private static String failure(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "cancelled";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "blocked";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "conflict";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "incompatible";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "invalid_app";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "storage";
            default:
                return "failed";
        }
    }

    private static synchronized JSONObject describe(Operation mine) {
        try {
            JSONObject out =
                    new JSONObject()
                            .put("operation", mine.id)
                            .put("package", mine.target.name)
                            .put("state", mine.state);
            // Android removes whatever version is there once the user confirms.
            return mine.session < 0 ? out : out.put("version", mine.target.version);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
