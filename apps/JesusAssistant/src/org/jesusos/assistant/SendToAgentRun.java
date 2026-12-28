package org.jesusos.assistant;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One message that the user confirmed, and the answer to it. It outlives the screen: when the user
 * leaves, the live reply takes over as soon as the conversation has a name. Main thread only.
 */
final class SendToAgentRun {
    private static final int[] RETRY_MS = {1_000, 4_000, 10_000};

    /** From the tap on Stop, however often the connection is lost until then. */
    private static final long STOP_MS = 20_000;

    final String question, machine;
    final boolean remote;
    final LiveReplyState state;

    /** The user asked to stop, but the run hasn't confirmed it. */
    boolean stopping;

    /** The message surely never reached the agent, so it can be changed. */
    boolean unsent;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable unconfirmed = this::stopLost;
    private Runnable listener;
    private JSONObject request;
    private ReplyStream stream;
    private int lost;
    private boolean left;

    SendToAgentRun(
            Context context, JSONObject request, String question, String machine, boolean remote)
            throws JSONException {
        app = context.getApplicationContext();
        this.request = request;
        this.question = question;
        this.machine = machine;
        this.remote = remote;
        state = new LiveReplyState(request.getString("environmentId"), "");
        // Keep the original destination even after the request (including any file) is released.
        if (remote) state.route = request.getString("routeId");
        state.sent(
                new LiveReplyState.Command(
                        request.getString("commandId"), request.getString("messageId"), question));
    }

    void listen(Runnable changed) {
        listener = changed;
    }

    /** Only from a tap on Send, or on Send again. */
    void dispatch() {
        if (stream != null) stream.close();
        main.removeCallbacks(unconfirmed);
        lost = 0;
        stopping = false;
        stream = new ReplyStream(app, this::onSnapshot);
        stream.start(request);
    }

    /** The same message with the same IDs, which T3 accepts at most once. */
    void retry() {
        if (request != null && state.retry() != null) dispatch();
    }

    boolean canRetry() {
        return request != null && !stopping && state.offer() == LiveReplyState.Offer.SEND_AGAIN;
    }

    void stop() {
        if (stopping || !state.live()) return;
        stopping = true;
        state.stop();
        stream.cancel();
        main.postDelayed(unconfirmed, STOP_MS);
    }

    /** Nobody confirmed Stop in time. A late answer still counts while the screen is open. */
    private void stopLost() {
        if (!state.stopping()) return;
        state.stopLost();
        request = null;
        if (listener != null) listener.run();
        if (left) handOver();
    }

    /** Opens this conversation in Agents. */
    void openChat(Context from) {
        if (state.threadId.isEmpty()) return;
        stream.openChat(from);
        // The user may open the thread to check a pending Stop. Keep delivering
        // that request, including a scheduled reconnect, until the deadline.
        if (state.stopping()) leave();
        else close();
    }

    /** The user went somewhere else. The run goes on. */
    void leave() {
        if (left) return;
        left = true;
        listener = null;
        handOver();
    }

    private void close() {
        left = true;
        listener = null;
        request = null;
        main.removeCallbacksAndMessages(null);
        stream.close();
    }

    private void handOver() {
        // Until it has a name nothing else can follow it, and a stop must not get lost.
        if (state.live() && (stopping || state.threadId.isEmpty())) return;
        if (state.live()) {
            LiveReply live = LiveReply.get(app);
            // Another conversation keeps its card. This one is in Agents either way.
            if (!live.live())
                live.follow(
                        state.environmentId,
                        state.threadId,
                        state.turnId,
                        state.messageId,
                        !remote,
                        state.route);
        }
        close();
    }

    private void attach() {
        try {
            JSONObject run =
                    new JSONObject()
                            .put("environmentId", state.environmentId)
                            .put("threadId", state.threadId)
                            .put("messageId", state.messageId);
            if (!state.turnId.isEmpty()) run.put("turnId", state.turnId);
            stream.close();
            stream = new ReplyStream(app, this::onSnapshot);
            stream.attach(run);
            if (stopping) stream.cancel();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void onSnapshot(JSONObject s) {
        boolean refused = s.has("accepted") && !s.optBoolean("accepted", true);
        if (!lost(s, refused)) {
            if (!state.apply(
                    s.optLong("seq"),
                    s.optString("environmentId"),
                    s.optString("threadId"),
                    s.optString("turnId"),
                    s.optString("state"),
                    s.optString("text"),
                    s.optBoolean("truncated"),
                    s.optString("reason"),
                    s.optString("kind"),
                    refused,
                    s.optString("promptId", ""))) return;
            if (state.ended()) {
                main.removeCallbacks(unconfirmed);
                unsent = state.editable();
                if (!canRetry()) request = null;
            }
        }
        if (listener != null) listener.run();
        if (!left) return;
        if (unsent && !stopping && ScreenCapture.unlocked(app))
            Toast.makeText(app, R.string.send_to_agent_left_unsent, Toast.LENGTH_LONG).show();
        handOver();
    }

    /**
     * The connection to the phone's T3 service can end before the run does. Look at the run again
     * before calling that a failure. This only watches and never sends the message again.
     */
    private boolean lost(JSONObject s, boolean refused) {
        if (!"failed".equals(s.optString("state"))) {
            // Each new connection says "working" again before a stop fails on it.
            if (!stopping) lost = 0;
            return false;
        }
        if (!"other".equals(s.optString("reason"))
                || refused
                || !state.live()
                || state.threadId.isEmpty()
                || lost >= RETRY_MS.length) return false;
        state.reconnect();
        ReplyStream ended = stream;
        main.postDelayed(
                () -> {
                    if (stream == ended && state.live()) attach();
                },
                RETRY_MS[lost++]);
        return true;
    }
}
