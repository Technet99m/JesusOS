package org.jesusos.phoneagent;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** A task can only be started locally. One observation permits exactly one decision. */
final class Decisions {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static long session;
    private static String taskId;
    private static Decision pending;
    private static String state = "idle";

    static final class Decision {
        final String id = UUID.randomUUID().toString();
        final Consumer<JSONObject> receive;
        long deadline = SystemClock.elapsedRealtime() + 60000;
        final byte[] data;
        final Runnable expire = () -> finish(this, null);
        private int holds;
        private Runnable heldFinish;

        Decision(JSONObject payload, Consumer<JSONObject> receive) throws JSONException {
            this.receive = receive;
            data = payload.put("id", id).toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    static synchronized void begin(String id) {
        taskId = id;
        session++;
        clear("working");
    }

    static synchronized void offer(JSONObject payload, Consumer<JSONObject> receive)
            throws JSONException {
        pending = new Decision(payload, receive);
        state = "queued";
        main.postDelayed(pending.expire, 60000);
        Decisions.class.notifyAll();
    }

    static synchronized void clear(String reason) {
        if (pending != null) main.removeCallbacks(pending.expire);
        pending = null;
        state = reason;
        Decisions.class.notifyAll();
    }

    /** The task waits for the user. The guest is told so and keeps asking for the next state. */
    static synchronized void waiting(boolean user) {
        if (pending != null || !(user ? "working" : "asking").equals(state)) return;
        state = user ? "asking" : "working";
        Decisions.class.notifyAll();
    }

    private static void finish(Decision decision, JSONObject action) {
        synchronized (Decisions.class) {
            if (pending != decision) return;
            if (decision.holds > 0) {
                if (decision.heldFinish == null)
                    decision.heldFinish = () -> finish(decision, action);
                return;
            }
            clear("working");
        }
        decision.receive.accept(SystemClock.elapsedRealtime() >= decision.deadline ? null : action);
    }

    /**
     * Keeps the current decision of this task from running while a cancellation is on its way to
     * the main thread. Ending the task drops the decision and wakes next(). Returns null if there
     * is nothing to hold.
     */
    static synchronized Decision hold(Object id) {
        if (pending == null || taskId == null || !taskId.equals(id)) return null;
        pending.holds++;
        return pending;
    }

    /**
     * Call once per hold, after the cancellation was posted, so that this runs behind it. If the
     * task did not end, for example because the ID was not cancellable, the decision runs now.
     */
    static void release(Decision decision) {
        main.post(
                () -> {
                    Runnable finish;
                    synchronized (Decisions.class) {
                        if (--decision.holds > 0) return;
                        finish = decision.heldFinish;
                        decision.heldFinish = null;
                    }
                    if (finish != null) finish.run();
                });
    }

    // Keep the grant through the terminal result, replacing it only on a fresh start.
    // Hold the same monitor through validation and claim. next() also checks the
    // session after waiting, so a second start can never supply the reply.
    static synchronized byte[] exchange(JSONObject request)
            throws JSONException, InterruptedException {
        if (taskId == null ? request.has("taskId") : !taskId.equals(request.remove("taskId")))
            return state("stale");
        String op = request.optString("op");
        if (request.length() == 1 && "status".equals(op)) return state(status());
        if (request.length() == 1 && "observe".equals(op)) {
            byte[] current = observe();
            return current == null ? state(status()) : current;
        }
        if ("act".equals(op) && request.length() == 3 && request.opt("id") instanceof String)
            return next(request.getString("id"), request.getJSONObject("decision"));
        return state("invalid");
    }

    static synchronized String status() {
        if (pending != null && SystemClock.elapsedRealtime() >= pending.deadline) return "timeout";
        return state;
    }

    static synchronized byte[] observe() {
        if (pending == null || (!"queued".equals(status()) && !"claimed".equals(status())))
            return null;
        // Give the first claimant its full decision window after model startup.
        // Re-reading an observation must never extend it. The task has a separate total limit.
        if ("queued".equals(state)) {
            main.removeCallbacks(pending.expire);
            pending.deadline = SystemClock.elapsedRealtime() + 60000;
            main.postDelayed(pending.expire, 60000);
        }
        state = "claimed";
        return pending.data;
    }

    static synchronized String claim() {
        return "claimed".equals(status()) ? pending.id : "";
    }

    static synchronized boolean accept(String id, JSONObject decision) {
        if (id.isEmpty() || !id.equals(claim())) return false;
        Decision current = pending;
        state = "working";
        main.post(() -> finish(current, decision));
        return true;
    }

    // Wait for an observation from this very run or its terminal result, never a later task.
    static synchronized byte[] next(String id, JSONObject action) throws InterruptedException {
        long run = session;
        if (!accept(id, action)) return state("stale");
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (session == run && "working".equals(state)) {
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) return state("working");
            Decisions.class.wait(left);
        }
        if (session != run) return state("stopped");
        byte[] data = observe();
        return data != null ? data : state(status());
    }

    static byte[] state(String code) {
        return ("{\"state\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8);
    }
}
