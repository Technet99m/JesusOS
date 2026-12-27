package org.jesusos.phoneagent;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;

/**
 * Asks the assistant to run the local agent for one task the user started here. Failures reach
 * {@link AgentService#manualFailed} on the main thread, and never after the task is cancelled.
 */
final class ManualRun {
    private static final String AUTHORITY = Access.ASSISTANT + ".phone";
    // The agent can finish just before Android reports the task's own result.
    private static final long FINISH_MS = 3000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static ManualRun current;

    private final Context context;
    private final String id;
    private final boolean theme;

    private ManualRun(Context context, String id, boolean theme) {
        this.context = context;
        this.id = id;
        this.theme = theme;
    }

    /**
     * Call once per fresh random UUID, after {@link Decisions#begin}. A theme task keeps the
     * runtime's narrower dark theme operation.
     */
    static void start(Context context, String id, boolean theme) {
        ManualRun run = new ManualRun(context.getApplicationContext(), id, theme);
        ManualRun previous;
        synchronized (ManualRun.class) {
            previous = current;
            current = run;
        }
        if (previous != null) previous.revoke();
        new Thread(run::run, "phone-manual").start();
    }

    /** Safe to call for any outcome, more than once, or with an ID that never started. */
    static void cancel(String id) {
        ManualRun run;
        synchronized (ManualRun.class) {
            if (current == null || !current.id.equals(id)) return;
            run = current;
            current = null;
        }
        run.revoke();
    }

    // The assistant remembers a cancelled ID, so this may overtake the start.
    private void revoke() {
        new Thread(() -> call("cancel"), "phone-manual-stop").start();
    }

    private boolean live() {
        synchronized (ManualRun.class) {
            return current == this;
        }
    }

    private void run() {
        if (!live()) return;
        String state = call(theme ? "theme" : "start");
        main.postDelayed(
                () -> {
                    synchronized (ManualRun.class) {
                        if (current != this) return;
                        current = null;
                    }
                    AgentService.manualFailed(id, message(state));
                },
                "finished".equals(state) ? FINISH_MS : 0);
    }

    private String call(String method) {
        try {
            ProviderInfo provider =
                    context.getPackageManager().resolveContentProvider(AUTHORITY, 0);
            if (provider == null
                    || !Access.ASSISTANT.equals(provider.packageName)
                    || (provider.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || !Access.assistant(context, provider.applicationInfo.uid))
                return "unavailable";
            // A stable client would make Android kill this process if the assistant died.
            try (ContentProviderClient client =
                    context.getContentResolver()
                            .acquireUnstableContentProviderClient(AUTHORITY)) {
                if (client == null) return "unavailable";
                Bundle reply = client.call(method, id, null);
                return reply == null ? "failed" : reply.getString("state", "failed");
            }
        } catch (RemoteException | RuntimeException failed) {
            // The task may have started, so never send it again.
            return "failed";
        }
    }

    private static String message(String state) {
        switch (state) {
            case "signed_out":
                return "Open T3 Code and sign in, then start again.";
            case "busy":
                return "The agent is busy. Try again when the current request finishes.";
            case "timeout":
                return "The agent took too long. Check the screen, then start again.";
            case "unsupported":
                return "This action isn’t supported. Try a simpler task in one app.";
            case "unavailable":
                return "The agent isn’t ready. Open T3 Code to check it, then start again.";
            case "finished":
                return "The agent ended without confirming the result. Check the screen.";
            case "invalid":
                return "The agent couldn’t accept this task. Start it again.";
            default:
                return "The agent stopped unexpectedly. Check the screen, then start again.";
        }
    }
}
