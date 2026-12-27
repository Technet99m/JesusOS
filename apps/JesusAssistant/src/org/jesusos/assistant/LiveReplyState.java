package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;

/**
 * What the live reply knows about one conversation, and what it may show and offer. Has no Android
 * types, so its rules can be tested on any machine. Used on the main thread only.
 */
final class LiveReplyState {
    enum Phase {
        /** Nothing was asked yet. */
        IDLE,
        /** Handed to the stream, which has not said that T3 accepted it. */
        SENDING,
        /** The agent works, with or without text so far. */
        WORKING,
        /** The agent can't go on without the user. */
        WAITING,
        DONE,
        STOPPED,
        FAILED
    }

    /** The one main button the card may offer. */
    enum Offer {
        NONE,
        /** Lets the agent go on after the user did a step. */
        CONTINUE,
        /** Approvals are only ever answered in the chat. */
        OPEN_CHAT,
        SIGN_IN,
        /** Repeats the same command, which T3 accepts at most once. */
        SEND_AGAIN
    }

    static final class Turn {
        final String question;
        String answer = "";

        Turn(String question) {
            this.question = question;
        }
    }

    /** One request, exactly as it was first sent. A retry must repeat all of it unchanged. */
    static final class Command {
        final String commandId, messageId, text;

        Command(String commandId, String messageId, String text) {
            this.commandId = commandId;
            this.messageId = messageId;
            this.text = text;
        }
    }

    /** The environment of a question that runs on this phone, before T3 has named it. */
    static final String LOCAL = "local";

    private static final int MAX_TURNS = 20;

    final List<Turn> turns = new ArrayList<>();
    String environmentId, threadId, turnId = "", messageId = "", title = "", machine = "";
    Phase phase = Phase.IDLE;
    String reason = "", kind = "";
    boolean truncated, reconnecting;
    /** Whether it runs on this phone. The ID alone doesn't say so once T3 has replaced it. */
    boolean local;
    /** Whether the user has seen the current outcome. */
    boolean seen = true;

    private Command command;
    private boolean refused, stopped;
    private long seq = -1;

    LiveReplyState(String environmentId, String threadId) {
        this.environmentId = environmentId;
        local = LOCAL.equals(environmentId);
        this.threadId = threadId;
    }

    void sent(Command next) {
        // A refused question was never asked, so the corrected one takes its place.
        if (editable()) turns.remove(turns.size() - 1);
        command = next;
        messageId = next.messageId;
        turns.add(new Turn(next.text));
        if (turns.size() > MAX_TURNS) turns.remove(0);
        begin();
    }

    /** Watching a run that this card did not start. */
    void attached(String turn) {
        turns.add(new Turn(""));
        begin();
        turnId = turn == null ? "" : turn;
        phase = Phase.WORKING;
    }

    /** The same command goes out once more, so the question isn't listed twice. */
    Command retry() {
        if (offer() != Offer.SEND_AGAIN) return null;
        turns.get(turns.size() - 1).answer = "";
        begin();
        return command;
    }

    /** The connection to a run was lost. The next snapshots come from a new one. */
    void reconnect() {
        reconnecting = true;
        seq = -1;
    }

    private void begin() {
        phase = Phase.SENDING;
        turnId = reason = kind = "";
        truncated = reconnecting = refused = stopped = false;
        seen = true;
        seq = -1;
    }

    /**
     * Takes one snapshot. Returns false if it belongs to another conversation or run, or is older
     * than what is shown.
     */
    boolean apply(
            long number,
            String environment,
            String thread,
            String turn,
            String state,
            String text,
            boolean cut,
            String why,
            String what,
            boolean rejected) {
        if (phase == Phase.IDLE || number <= seq) return false;
        // "local" is a request for this phone. T3 answers with the phone's own ID, unless it never
        // got that far.
        if (!environmentId.equals(environment)
                && !environmentId.equals(LOCAL)
                && !environment.equals(LOCAL)) return false;
        // A new conversation gets its ID with the first snapshot. It never changes after that.
        if (!threadId.isEmpty() && !thread.isEmpty() && !threadId.equals(thread)) return false;
        if (!turnId.isEmpty() && !turn.isEmpty() && !turnId.equals(turn)) return false;
        Phase next = phase(state);
        if (next == null) return false;
        // An ended run stays ended, whatever arrives late.
        if (ended() && next != phase) return false;
        seq = number;
        if (!environment.isEmpty() && !environment.equals(LOCAL)) environmentId = environment;
        if (threadId.isEmpty()) threadId = thread;
        if (turnId.isEmpty()) turnId = turn;
        reconnecting = "offline".equals(why) && next != Phase.FAILED;
        if (next != phase && (next == Phase.WAITING || terminal(next))) seen = false;
        if (next == Phase.STOPPED) stopped = true;
        phase = next;
        reason = why;
        kind = what;
        refused = rejected;
        // Reconnecting or a state change without text must not wipe what the user is reading.
        if (!text.isEmpty()) {
            turns.get(turns.size() - 1).answer = text;
            truncated = cut;
        }
        return true;
    }

    /** The user pressed Stop, here or on the Phone Use bar. Nothing in this run may go on. */
    void stop() {
        stopped = true;
        if (running() || phase == Phase.WAITING) phase = Phase.STOPPED;
    }

    private static Phase phase(String state) {
        switch (state) {
            case "queued":
            case "working":
                return Phase.WORKING;
            case "waiting":
                return Phase.WAITING;
            case "complete":
                return Phase.DONE;
            case "interrupted":
                return Phase.STOPPED;
            case "failed":
                return Phase.FAILED;
            default:
                return null;
        }
    }

    private static boolean terminal(Phase phase) {
        return phase == Phase.DONE || phase == Phase.STOPPED || phase == Phase.FAILED;
    }

    boolean ended() {
        return terminal(phase);
    }

    boolean running() {
        return phase == Phase.SENDING || phase == Phase.WORKING;
    }

    /** Whether the stream still has something to say. */
    boolean live() {
        return running() || phase == Phase.WAITING;
    }

    String question() {
        return turns.isEmpty() ? "" : turns.get(turns.size() - 1).question;
    }

    String answer() {
        return turns.isEmpty() ? "" : turns.get(turns.size() - 1).answer;
    }

    /** Whether the question surely never became a message, so its text may be changed. */
    boolean editable() {
        return phase == Phase.FAILED && refused;
    }

    Offer offer() {
        if (phase == Phase.WAITING) {
            if ("approval".equals(kind)) return Offer.OPEN_CHAT;
            return "user_step".equals(kind) && !stopped ? Offer.CONTINUE : Offer.OPEN_CHAT;
        }
        if (phase != Phase.FAILED || stopped) return Offer.NONE;
        if ("signed_out".equals(reason)) return Offer.SIGN_IN;
        // After an answer has started, the request surely arrived.
        return command != null && answer().isEmpty() && !"limit".equals(reason)
                ? Offer.SEND_AGAIN
                : Offer.NONE;
    }

    /** Whether the user may write here now. T3 runs one request per conversation at a time. */
    boolean canReply() {
        return !running() && !threadId.isEmpty() || editable();
    }
}
