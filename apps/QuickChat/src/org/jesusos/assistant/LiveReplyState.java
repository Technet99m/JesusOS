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
        /** For a request that the card can't show or answer. */
        OPEN_CHAT,
        /** Read the same run again without resending the question or Stop. */
        CHECK_STATUS,
        SIGN_IN,
        /** Repeats the same command, which T3 accepts at most once. */
        SEND_AGAIN,
        /** Asks a refused question in a new conversation. Repeating it would be refused again. */
        NEW_CHAT
    }

    static final class Turn {
        String question;
        String answer = "";
        boolean cut;
        List<Step> steps = List.of();

        Turn(String question) {
            this.question = question;
        }
    }

    /** One line of what the agent plans or does. */
    static final class Step {
        final String text;

        /** "pending", "running", "done" or "failed". */
        final String state;

        Step(String text, String state) {
            this.text = text;
            this.state = state;
        }

        boolean done() {
            return state.equals("done");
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
    private static final String UNCLEAR = "stop_unclear";

    final List<Turn> turns = new ArrayList<>();
    String environmentId, threadId, turnId = "", messageId = "", title = "", machine = "";
    Phase phase = Phase.IDLE;
    String reason = "", kind = "";

    /** The link to the other machine this conversation began with, if that is known. */
    String route = "";

    String selection = "";

    boolean truncated, reconnecting;

    /** Whether it runs on this phone. The ID alone doesn't say so once T3 has replaced it. */
    boolean local;

    /** What the agent waits for, or null if only T3 can show it. */
    LiveAsk ask;

    /** Whether the service passes an answer on. A linked machine only takes one in its own T3. */
    boolean answerable;

    /** Whether the link to the other machine gives its agents less than full access. */
    boolean capped;

    /** "sending", "stale" or "failed" while an answer to {@link #ask} is under way, or empty. */
    String answer = "";

    /**
     * The calls with which this run started phone tasks. Only Stop on the bar of one of them also
     * ends this run.
     */
    List<String> phoneCalls = List.of();

    /** Whether the user has seen the current outcome. */
    boolean seen = true;

    private Command command;
    private boolean refused, stopped, stopping, repeated;

    /** Whether this only assumes that the run still goes on, until the first report about it. */
    private boolean assumed;

    /** Whether the run is followed over a new connection that has not confirmed anything yet. */
    private boolean resumed;

    /** Whether the last answer was refused and the user can't have tried again yet. */
    private boolean rejected;

    boolean queued;
    private long seq = -1;

    LiveReplyState(String environmentId, String threadId) {
        this.environmentId = environmentId;
        local = LOCAL.equals(environmentId);
        this.threadId = threadId;
    }

    /** A thread ID only identifies a conversation within its own environment. */
    boolean sameConversation(String environment, String thread, boolean onPhone) {
        return !thread.isEmpty()
                && threadId.equals(thread)
                && local == onPhone
                && (environmentId.equals(environment)
                        || local && (LOCAL.equals(environmentId) || LOCAL.equals(environment)));
    }

    void sent(Command next) {
        // A refused question was never asked, so the corrected one takes its place.
        if (editable()) turns.remove(turns.size() - 1);
        repeated = false;
        command = next;
        messageId = next.messageId;
        turns.add(new Turn(next.text));
        if (turns.size() > MAX_TURNS) turns.remove(0);
        begin();
    }

    /**
     * Retain the original link when a share becomes a card. The environment alone can be re-paired.
     */
    void attached(String turn, String message, boolean onPhone, String link) {
        local = onPhone;
        route = onPhone ? "" : link;
        attached(turn);
        messageId = message;
    }

    /** Watching a run that this card did not start. */
    void attached(String turn) {
        turns.add(new Turn(""));
        begin();
        turnId = turn == null ? "" : turn;
        phase = Phase.WORKING;
        assumed = true;
    }

    /** A text-only fallback can still observe this turn, but cannot restore or replay its input. */
    void discardRequest() {
        command = null;
    }

    boolean hasRequest() {
        return command != null;
    }

    /** Never restore text or attachments over a newer invocation or into a retired prompt. */
    String restoreQuestion(boolean newSubject, String written) {
        if (newSubject || !hasRequest()) return null;
        return written.trim().isEmpty() ? question() : question() + "\n\n" + written;
    }

    /** The same command goes out once more, so the question isn't listed twice. */
    Command retry() {
        if (offer() != Offer.SEND_AGAIN) return null;
        repeated = true;
        turns.get(turns.size() - 1).answer = "";
        begin();
        return command;
    }

    /** The connection to a run was lost. The next snapshots come from a new one. */
    void reconnect() {
        reconnecting = resumed = true;
        seq = -1;
    }

    private void begin() {
        phase = Phase.SENDING;
        turnId = reason = kind = "";
        truncated = reconnecting = resumed = rejected = false;
        refused = stopped = stopping = queued = assumed = false;
        ask = null;
        answer = "";
        phoneCalls = List.of();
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
        return apply(number, environment, thread, turn, state, text, cut, why, what, rejected, "");
    }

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
            boolean rejected,
            String prompt) {
        if (phase == Phase.IDLE || number <= seq) return false;
        // "local" is a request for this phone. T3 answers with the phone's own ID, unless it never
        // got that far.
        // A question that couldn't even be read is refused without naming any.
        if (!environmentId.equals(environment)
                && !environmentId.equals(LOCAL)
                && !(local && environment.equals(LOCAL))
                && !(environment.isEmpty() && rejected && phase == Phase.SENDING)) return false;
        // A new conversation gets its ID with the first snapshot. It never changes after that.
        if (!threadId.isEmpty() && !thread.isEmpty() && !threadId.equals(thread)) return false;
        if (!prompt.isEmpty() && !messageId.isEmpty() && !messageId.equals(prompt)) return false;
        // An answer's message ID changes as it streams. Only the original
        // user prompt, verified by the service, can follow a queue promotion.
        boolean moved = !turnId.isEmpty() && !turn.isEmpty() && !turnId.equals(turn);
        if (moved
                && (!queued
                        || rejected
                        || prompt.isEmpty()
                        || !messageId.equals(prompt)
                        || thread.isEmpty()
                        || !threadId.equals(thread)
                        || !environmentId.equals(environment)
                        || "queued".equals(state)
                        || !why.isEmpty())) return false;
        Phase next = phase(state);
        if (next == null) return false;
        // An ended run stays ended, whatever arrives late. Only a missing answer to Stop can
        // still come.
        boolean neverSent = rejected && !repeated;
        // A failed run has no reason. Only failures to reach or observe it carry one.
        boolean unknown = next == Phase.FAILED && !neverSent && !why.isEmpty();
        if (ended() && next != phase && !stopUnclear()) return false;
        boolean learned =
                !rejected
                        && ((threadId.isEmpty() && !thread.isEmpty())
                                || (turnId.isEmpty() && !turn.isEmpty()));
        seq = number;
        if (!environment.isEmpty() && !environment.equals(LOCAL)) environmentId = environment;
        if (threadId.isEmpty() && !rejected) threadId = thread;
        if ((turnId.isEmpty() || moved) && !rejected) turnId = turn;
        if (!turn.isEmpty() && why.isEmpty()) queued = "queued".equals(state);
        // Acceptance can arrive after the Stop deadline. Retain the destination for
        // a status check without claiming a result or clearing the warning.
        if (stopUnclear() && (unknown || !terminal(next))) return learned;
        reconnecting = "offline".equals(why) && next != Phase.FAILED;
        if (!reconnecting) assumed = false;
        if (next != phase && (next == Phase.WAITING || terminal(next))) seen = false;
        if (next == Phase.STOPPED) stopped = true;
        if (terminal(next)) stopping = false;
        phase = next;
        // A failed observation after Stop says nothing about whether the run stopped.
        reason = stopped && unknown ? UNCLEAR : why;
        kind = what;
        if (next != Phase.WAITING) {
            ask = null;
            answer = "";
        }
        // Even a definitive refusal of a retry can't rule out delivery of the original.
        refused = neverSent;
        // Reconnecting or a state change without text must not wipe what the user is reading.
        if (!text.isEmpty()) {
            turns.get(turns.size() - 1).answer = text;
            truncated = cut;
        } else if (next == Phase.DONE && !answer().isEmpty()) {
            // An empty final snapshot left the earlier streaming preview on the card.
            truncated = true;
        }
        return true;
    }

    /**
     * The one chat that made this call, or null if that isn't certain. Nothing may be stopped or
     * asked in another chat.
     */
    static LiveReplyState owner(List<LiveReplyState> chats, String call) {
        LiveReplyState found = null;
        for (LiveReplyState each : chats) {
            if (!each.live() || !each.local || !each.phoneCalls.contains(call)) continue;
            if (found != null) return null;
            found = each;
        }
        return found;
    }

    /**
     * The owner of this call if the user may still decide something for it. Stop already did, even
     * while nothing has confirmed it yet.
     */
    static LiveReplyState asker(List<LiveReplyState> chats, String call) {
        LiveReplyState owner = owner(chats, call);
        return owner == null || owner.stopping ? null : owner;
    }

    /**
     * The rest of a snapshot that {@link #apply} has just taken. Steps are complete or null. Returns
     * whether the request that is open now may be answered once more, because the last answer didn't
     * get through.
     */
    boolean detail(
            List<Step> steps, LiveAsk open, boolean canAnswer, String answered, String how) {
        String before = answer;
        if (steps != null) turn().steps = steps;
        answerable = canAnswer;
        boolean same = ask != null && ask.same(open);
        ask = phase == Phase.WAITING ? open : null;
        if (ask != null && ask.id.equals(answered)) answer = how;
        else if (!same || ask == null || resumed && !reconnecting) answer = "";
        boolean refusal = answer.equals("failed") || answer.equals("stale");
        // Losing the connection can itself refuse the answer. The report that says so can't be
        // acted on yet, and the next one looks the same.
        rejected = refusal && (rejected || !answer.equals(before));
        if (reconnecting) return false;
        // The service forgets an answer with its connection. If the request is still open on the new
        // one, the answer was lost.
        boolean retry = ask != null && (resumed && answer.isEmpty() || rejected);
        resumed = rejected = false;
        return retry;
    }

    /**
     * What was asked before this card began to watch, oldest first, and the question it watches.
     * Questions that were asked here are on the card already.
     */
    void recall(List<Turn> earlier, String question) {
        if (turns.size() != 1 || !question().isEmpty()) return;
        turn().question = question;
        turns.addAll(0, earlier.subList(Math.max(0, earlier.size() - MAX_TURNS + 1), earlier.size()));
    }

    /** Whether the card itself can take the user's decision now. */
    boolean asks() {
        return phase == Phase.WAITING && ask != null && answerable && !stopping;
    }

    private Turn turn() {
        return turns.get(turns.size() - 1);
    }

    List<Step> steps() {
        return turns.isEmpty() ? List.of() : turn().steps;
    }

    /**
     * The user pressed Stop, here or on the Phone Use bar. Nothing is offered any more, but it only
     * counts as stopped once the agent's machine says so.
     */
    void stop() {
        if (!live()) return;
        stopped = stopping = true;
    }

    boolean stopping() {
        return stopping;
    }

    boolean stopRequested() {
        return stopped;
    }

    /** Restore uncertainty only. A restart must never issue an interrupt. */
    void restoreStop() {
        stopped = true;
    }

    /** Stop came before anything was sent. */
    void unsent() {
        stopping = false;
        phase = Phase.STOPPED;
    }

    /** Nobody confirmed Stop, so don't claim it. */
    void stopLost() {
        if (!stopping) return;
        stopping = false;
        reconnecting = false;
        seen = false;
        phase = Phase.FAILED;
        reason = UNCLEAR;
    }

    boolean stopUnclear() {
        return phase == Phase.FAILED && UNCLEAR.equals(reason);
    }

    boolean named() {
        return !threadId.isEmpty() && !LOCAL.equals(environmentId) && !environmentId.isEmpty();
    }

    // Losing observation does not mean the run ended. A fresh question could
    // duplicate it or queue behind an approval the user can no longer see.
    boolean observationLost() {
        return phase == Phase.FAILED
                && !refused
                && named()
                && (!turnId.isEmpty() || !messageId.isEmpty())
                && !reason.isEmpty()
                && !stopUnclear();
    }

    boolean checkStatus() {
        if (offer() != Offer.CHECK_STATUS) return false;
        phase = Phase.WORKING;
        assumed = true;
        reconnect();
        return true;
    }

    /** The question could not be put together, so it surely never left. */
    void refuse() {
        phase = Phase.FAILED;
        reason = "other";
        refused = true;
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

    /** Only a known outcome may age out of the recent conversation. */
    boolean settled() {
        return ended() && !stopUnclear() && !observationLost();
    }

    boolean running() {
        return phase == Phase.SENDING || phase == Phase.WORKING;
    }

    /**
     * Whether the agent may start a phone task for this chat while the card shows it. Stop holds
     * even if nothing ever confirmed it.
     */
    boolean mayUsePhone() {
        return local && live() && !stopped && !assumed;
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
        if (stopping) return Offer.NONE;
        if (phase == Phase.FAILED && "signed_out".equals(reason)) return Offer.SIGN_IN;
        if (observationLost() && (command == null || !answer().isEmpty() || "limit".equals(reason)))
            return Offer.CHECK_STATUS;
        if (stopUnclear()) {
            return named() && (!turnId.isEmpty() || !messageId.isEmpty())
                    ? Offer.CHECK_STATUS
                    : Offer.NONE;
        }
        if (phase == Phase.WAITING) {
            // A message from here would only wait behind the request, unseen.
            return named() && !asks() ? Offer.OPEN_CHAT : Offer.NONE;
        }
        if (phase != Phase.FAILED || stopped) return Offer.NONE;
        if (refused) return Offer.NEW_CHAT;
        // After an answer has started, the request surely arrived.
        return command != null && answer().isEmpty() && !reason.isEmpty() && !"limit".equals(reason)
                ? Offer.SEND_AGAIN
                : Offer.NONE;
    }

    /** Whether the user may write here now. T3 runs one request per conversation at a time. */
    boolean canReply() {
        return !stopUnclear()
                && !observationLost()
                && (!live() && !stopping && !threadId.isEmpty() || editable());
    }
}
