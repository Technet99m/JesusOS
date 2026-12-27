package org.jesusos.phoneagent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;

/** Settles a cancellation on the main thread, like the real one, but without a prompt. */
final class InteractiveConsent {
    static volatile String cancellable;

    static byte[] handle(Context context, JSONObject request) throws InterruptedException {
        if (!"cancel".equals(request.opt("op"))) return null;
        Object id = request.opt("taskId");
        FutureTask<String> task =
                new FutureTask<>(
                        () -> {
                            if (!id.equals(cancellable)) return "stale";
                            Decisions.clear("stopped");
                            return "stopped";
                        });
        new Handler(Looper.getMainLooper()).post(task);
        try {
            return Decisions.state(task.get());
        } catch (ExecutionException failed) {
            throw new IllegalStateException(failed);
        }
    }

    static void close() {}
}
