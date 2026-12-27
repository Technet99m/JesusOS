package org.jesusos.assistant;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One explicit Insert tap. Remove the card before preparing, keep Stop visible, and never retry an
 * uncertain result. All methods and callbacks run on the UI thread. No operation sends a message.
 */
final class DraftPermit {
    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
    private final Context app;
    private final String token;
    private final String id = UUID.randomUUID().toString();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean started, ready, cancelled;

    /** Before the prompt covers the source. Keep only this opaque handle with the conversation. */
    static void remember(Context context, String packageName, Consumer<String> callback) {
        remember(context, packageName, null, callback);
    }

    /** Only the controller can confirm that the editor still contains our own verified draft. */
    static void remember(
            Context context, String packageName, String previous, Consumer<String> callback) {
        DraftPermit source = new DraftPermit(context, null);
        Bundle args = new Bundle();
        args.putString("package", packageName);
        if (previous != null) args.putString("source", previous);
        source.request(
                "rememberDraft",
                args,
                state -> {
                    if ("remembered".equals(state)) callback.accept(source.id);
                    else if ("same".equals(state)) callback.accept(previous);
                    else callback.accept(null);
                });
    }

    DraftPermit(Context context, String token) {
        this.token = token;
        app = context.getApplicationContext();
    }

    void prepare(String packageName, Consumer<String> result) {
        if (started || cancelled || token == null) {
            result.accept("stale");
            return;
        }
        started = true;
        Bundle args = new Bundle();
        args.putString("source", token);
        args.putString("package", packageName);
        request(
                "prepareDraft",
                args,
                state -> {
                    ready = "ready".equals(state);
                    result.accept(state);
                });
    }

    void apply(String text, Consumer<String> result) {
        if (!ready || cancelled) {
            result.accept("stale");
            return;
        }
        ready = false;
        if (text == null || text.isBlank() || text.length() > 2000) {
            cancel();
            result.accept("invalid");
            return;
        }
        Bundle args = new Bundle();
        args.putString("text", text);
        request("applyDraft", args, result);
    }

    void cancel() {
        if (cancelled) return;
        cancelled = true;
        // Cancellation must not queue behind the call it is cancelling.
        if (started) new Thread(() -> call("cancelDraft", null), "cancel-draft").start();
    }

    private void request(String method, Bundle args, Consumer<String> result) {
        new Thread(
                        () -> {
                            String state = call(method, args);
                            main.post(
                                    () -> {
                                        if (!cancelled || "applyDraft".equals(method))
                                            result.accept(state);
                                    });
                        },
                        "draft-permit")
                .start();
    }

    private String call(String method, Bundle args) {
        try {
            ProviderInfo provider =
                    app.getPackageManager().resolveContentProvider(TASKS.getAuthority(), 0);
            if (provider == null
                    || !AgentProvider.CONTROLLER.equals(provider.packageName)
                    || !AgentProvider.trusted(app)
                    || (provider.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || (provider.applicationInfo.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0)
                return "unavailable";
            Bundle response = app.getContentResolver().call(TASKS, method, id, args);
            if (response != null) return response.getString("state", "unavailable");
        } catch (RuntimeException unavailable) {
            // Do not log the field, reply, or request.
        }
        return "applyDraft".equals(method) ? "unverified" : "unavailable";
    }
}
