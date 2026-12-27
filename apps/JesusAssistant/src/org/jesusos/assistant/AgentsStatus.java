package org.jesusos.assistant;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.accessibility.AccessibilityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * What {@link AgentsActivity} shows. Everything here is asked for when it is needed and nothing is
 * guessed. The runtime does not report whether an account is signed in, so neither does this.
 */
final class AgentsStatus {
    private static final int RUNTIME = 5901;
    private static final int CHECK_MS = 40_000;
    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
    private static final ComponentName PHONE_USE =
            new ComponentName(AgentProvider.CONTROLLER, AgentProvider.CONTROLLER + ".AgentService");

    /** Phone Use's current task. */
    static final class Phone {
        final boolean installed, on, running;

        /** Phone Use's own words about the last task, or empty. */
        final String outcome, resultId;

        private Phone(
                boolean installed, boolean on, boolean running, String outcome, String resultId) {
            this.installed = installed;
            this.on = on;
            this.running = running;
            this.outcome = outcome;
            this.resultId = resultId;
        }
    }

    private AgentsStatus() {}

    static Phone phone(Context context) {
        if (!AgentProvider.trusted(context)
                || context.getPackageManager()
                                .resolveService(new Intent().setComponent(PHONE_USE), 0)
                        == null) return new Phone(false, false, false, "", "");
        boolean on = false;
        for (AccessibilityServiceInfo service :
                context.getSystemService(AccessibilityManager.class)
                        .getEnabledAccessibilityServiceList(
                                AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            on |= PHONE_USE.flattenToShortString().equals(service.getId());
        }
        if (!on) return new Phone(true, false, false, "", "");
        Bundle task = null;
        ProviderInfo provider =
                context.getPackageManager().resolveContentProvider(TASKS.getAuthority(), 0);
        if (provider != null && AgentProvider.CONTROLLER.equals(provider.packageName)) {
            try {
                task = context.getContentResolver().call(TASKS, "overview", null, null);
            } catch (RuntimeException restarting) {
                // Asked again shortly.
            }
        }
        return task == null
                ? new Phone(true, true, false, "", "")
                : new Phone(
                        true,
                        true,
                        "running".equals(task.getString("state")),
                        task.getString("outcome", ""),
                        task.getString("resultId", ""));
    }

    /** Whether the on-phone agent service accepts connections. Sends no request. */
    static boolean serviceRuns() {
        try (LocalSocket socket = connect()) {
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    /**
     * Asks the service to test itself and its two servers. Not {@link T3Runtime#call}, which would
     * make T3 Code wait for this. Null if the service did not answer.
     */
    static JSONObject check(CancellationSignal signal) {
        if (signal.isCanceled()) return null;
        try (LocalSocket socket = connect()) {
            signal.setOnCancelListener(
                    () -> {
                        try {
                            socket.shutdownOutput();
                        } catch (IOException ignored) {
                        }
                    });
            if (signal.isCanceled()) return null;
            socket.setSoTimeout(CHECK_MS);
            JSONObject request =
                    new JSONObject()
                            .put("operation", "preflight")
                            .put("threadId", "")
                            .put("title", "");
            socket.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
            JSONObject reply = T3Runtime.read(socket.getInputStream());
            return reply.has("runtime") && reply.has("auth") && reply.has("model") ? reply : null;
        } catch (Exception unavailable) {
            return null;
        } finally {
            signal.setOnCancelListener(null);
        }
    }

    /** Stops a phone task and leaves agent mode on. */
    static void stopPhone(Context context) {
        context.sendBroadcast(
                new Intent(AgentMode.ACTION_STOP).setPackage(AgentProvider.CONTROLLER));
    }

    static boolean systemApp(Context context) {
        return (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    private static LocalSocket connect() throws IOException {
        LocalSocket socket = new LocalSocket();
        boolean trusted = false;
        try {
            socket.connect(
                    new LocalSocketAddress(
                            "org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT));
            // Any app can claim an abstract name.
            trusted = socket.getPeerCredentials().getUid() == RUNTIME;
            if (!trusted) throw new IOException();
            return socket;
        } finally {
            if (!trusted) socket.close();
        }
    }
}
