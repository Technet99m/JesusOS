package org.jesusos.assistant;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.CancellationSignal;
import android.view.accessibility.AccessibilityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * What the Agents app and its settings know about this phone. Everything here is asked for when it
 * is needed, and an unknown answer stays unknown.
 */
final class AgentsStatus {
    private static final int RUNTIME = 5901;
    private static final int CHECK_MS = 40_000;
    private static final int ACCOUNT_MS = 4_000;
    private static final ComponentName PHONE_USE =
            new ComponentName(AgentProvider.CONTROLLER, AgentProvider.CONTROLLER + ".AgentService");

    private AgentsStatus() {}

    /** Whether this image's own Phone Use is there to turn on. */
    static boolean phoneUseInstalled(Context context) {
        return AgentProvider.trusted(context)
                && context.getPackageManager()
                                .resolveService(new Intent().setComponent(PHONE_USE), 0)
                        != null;
    }

    /** Whether the user turned Phone Use on in Accessibility settings. */
    static boolean phoneUseOn(Context context) {
        for (AccessibilityServiceInfo service :
                context.getSystemService(AccessibilityManager.class)
                        .getEnabledAccessibilityServiceList(
                                AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (PHONE_USE.flattenToShortString().equals(service.getId())) return true;
        }
        return false;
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

    /** Whether an account is saved on this phone. Null if the service did not say. Any thread. */
    static Boolean signedIn() {
        try (LocalSocket socket = connect()) {
            socket.setSoTimeout(ACCOUNT_MS);
            JSONObject request =
                    new JSONObject()
                            .put("operation", "account")
                            .put("threadId", "")
                            .put("title", "");
            socket.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
            Object reply = T3Runtime.read(socket.getInputStream()).opt("signedIn");
            return reply instanceof Boolean ? (Boolean) reply : null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    // Older phone images reject unknown reply fields. Check support before
    // the first dispatch, never replay a prompt to negotiate a version.
    static boolean quickChats() {
        try (LocalSocket socket = connect()) {
            socket.setSoTimeout(800);
            socket.getOutputStream()
                    .write("{\"operation\":\"quickSupport\"}\n".getBytes(StandardCharsets.UTF_8));
            return Boolean.TRUE.equals(T3Runtime.read(socket.getInputStream()).opt("available"));
        } catch (Exception unavailable) {
            return false;
        }
    }

    static JSONObject models(Context app, boolean linked) {
        try (PeerRelay.Lease relay = linked ? PeerSettings.lease(app) : null;
                LocalSocket socket = connect()) {
            socket.setSoTimeout(CHECK_MS);
            JSONObject request =
                    new JSONObject().put("operation", linked ? "linkedModels" : "models");
            socket.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
            return T3Runtime.read(socket.getInputStream());
        } catch (Exception unavailable) {
            return null;
        }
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
