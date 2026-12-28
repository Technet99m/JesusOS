package org.jesusos.assistant.fixture.linked;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.jesusos.assistant.fixture.linked.T3Transport.Launch;
import org.jesusos.assistant.fixture.linked.T3Transport.Outcome;
import org.jesusos.assistant.fixture.linked.T3Transport.Reply;

/**
 * Durable requests to linked hosts. Use one instance per store, from one thread. Only {@link
 * Call#run} belongs on a worker. Nothing is sent without an explicit {@link #send}.
 */
public final class LinkedThreads {
    public static final int MAX_THREADS = 16;
    public static final int MAX_STEPS = 32;
    public static final int MAX_INSTRUCTION = 2000;

    public enum State {
        READY,
        SENDING,
        ACCEPTED,
        /** No reply. Check, or send again with the same request ID. */
        UNCERTAIN,
        OFFLINE,
        REVOKED,
        FAILED,
        /** The session that could reconcile this request is gone, so it cannot be sent again. */
        SESSION_LOST,
        CANCELLED
    }

    /** One launch or follow-up. Its ID and text never change. */
    public static final class Step {
        public final String requestId;
        public final String instruction;
        private State state = State.READY;
        private boolean maybeDelivered;
        private String sessionId = "";
        private Call call;

        private Step(String requestId, String instruction) {
            this.requestId = Destination.id(requestId);
            this.instruction = Quote.clean(instruction, MAX_INSTRUCTION);
        }

        public State state() {
            return state;
        }

        /** True if the host may have acted, even when a later attempt failed or was cancelled. */
        public boolean maybeDelivered() {
            return maybeDelivered;
        }

        private boolean closed() {
            return state == State.ACCEPTED || state == State.CANCELLED;
        }
    }

    /** A thread bound to one destination for life. */
    public static final class LinkedThread {
        public final Destination destination;
        public final Quote quote;
        private final List<Step> steps = new ArrayList<>();
        private String threadId = "";
        private String threadLink = "";

        private LinkedThread(Destination destination, Quote quote) {
            this.destination = destination;
            this.quote = quote;
        }

        /** The launch, followed by any follow-ups. */
        public List<Step> steps() {
            return Collections.unmodifiableList(steps);
        }

        public Step latest() {
            return steps.get(steps.size() - 1);
        }

        /** Empty until the host confirms the thread. */
        public String threadId() {
            return threadId;
        }

        public String threadLink() {
            return threadLink;
        }
    }

    /** One saved attempt. Run it once on a worker, then pass the reply to {@link #finish}. */
    public static final class Call {
        private final LinkedThread thread;
        private final Step step;
        private final boolean lookup;
        private final boolean previouslyMaybe;
        private final String sessionId;
        private final String threadId;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private Call(LinkedThread thread, Step step, boolean lookup, boolean previouslyMaybe) {
            this.thread = thread;
            this.step = step;
            this.lookup = lookup;
            this.previouslyMaybe = previouslyMaybe;
            this.sessionId = step.sessionId;
            this.threadId = thread.threadId;
        }

        public Reply run(T3Transport transport) {
            // A cancelled or repeated call never touches the transport.
            if (!claimed.compareAndSet(false, true)) {
                return Reply.of(Outcome.LOST);
            }
            try {
                Destination to = thread.destination;
                if (lookup) {
                    return transport.find(sessionId, step.requestId, to);
                }
                return threadId.isEmpty()
                        ? transport.launch(
                                new Launch(
                                        sessionId,
                                        step.requestId,
                                        to,
                                        step.instruction,
                                        thread.quote))
                        : transport.send(sessionId, step.requestId, to, threadId, step.instruction);
            } catch (RuntimeException unknown) {
                return Reply.of(Outcome.LOST);
            }
        }
    }

    private final RequestStore store;
    private final Supplier<String> ids;
    private final List<LinkedThread> threads = new ArrayList<>();

    /** Restores saved requests without sending. Throws IllegalArgumentException if malformed. */
    public LinkedThreads(RequestStore store, Supplier<String> ids) {
        this.store = store;
        this.ids = ids;
        restore(store.load());
    }

    public List<LinkedThread> threads() {
        return Collections.unmodifiableList(threads);
    }

    /** Saves a request for preview. Quote and destination must be the user's explicit choices. */
    public LinkedThread create(Destination destination, Quote quote, String instruction) {
        if (destination == null || quote == null) {
            throw new IllegalArgumentException("Select a comment, host and project");
        }
        if (threads.size() >= MAX_THREADS) {
            throw new IllegalStateException("Linked thread limit reached");
        }
        LinkedThread thread = new LinkedThread(destination, quote);
        thread.steps.add(new Step(ids.get(), instruction));
        threads.add(thread);
        if (!save()) {
            threads.remove(thread);
            throw new IllegalStateException("Request was not saved");
        }
        return thread;
    }

    /** Saves a follow-up for the same host and thread. */
    public Step followUp(LinkedThread thread, String instruction) {
        require(thread);
        if (thread.steps.get(0).state != State.ACCEPTED
                || !thread.latest().closed()
                || thread.steps.size() >= MAX_STEPS) {
            throw new IllegalStateException("This thread cannot take a follow-up");
        }
        Step step = new Step(ids.get(), instruction);
        thread.steps.add(step);
        if (!save()) {
            thread.steps.remove(step);
            throw new IllegalStateException("Follow-up was not saved");
        }
        return step;
    }

    /**
     * Saves the attempt, then returns it. Also serves as the explicit retry, with the same request
     * ID. Returns null if nothing may be sent, and the state says why.
     *
     * @param sessionId a stable, non-secret identifier for the T3 session, or null if signed out
     */
    public Call send(LinkedThread thread, String sessionId) {
        return begin(thread, sessionId, false);
    }

    /** Looks for an unconfirmed launch without creating one. Follow-ups have no lookup. */
    public Call check(LinkedThread thread, String sessionId) {
        require(thread);
        return thread.steps.size() == 1 && thread.latest().maybeDelivered
                ? begin(thread, sessionId, true)
                : null;
    }

    private Call begin(LinkedThread thread, String sessionId, boolean lookup) {
        require(thread);
        Step step = thread.latest();
        if (step.closed() || step.state == State.SENDING) {
            return null;
        }
        if (sessionId == null || (step.maybeDelivered && !sessionId.equals(step.sessionId))) {
            step.state = sessionId == null ? State.REVOKED : State.SESSION_LOST;
            save();
            return null;
        }
        State oldState = step.state;
        String oldSession = step.sessionId;
        boolean oldMaybe = step.maybeDelivered;
        step.sessionId = Destination.id(sessionId);
        step.state = State.SENDING;
        step.maybeDelivered = true;
        if (!save()) {
            step.sessionId = oldSession;
            step.state = oldState;
            step.maybeDelivered = oldMaybe;
            throw new IllegalStateException("Nothing sent because the request was not saved");
        }
        step.call = new Call(thread, step, lookup, oldMaybe);
        return step.call;
    }

    /**
     * Applies a reply. A cancelled request stays cancelled but still records a thread that turned
     * out to exist. Returns false if the call is stale or the result was not saved. An unsaved
     * result stays visible, and after a restart the request is uncertain again.
     */
    public boolean finish(Call call, Reply reply) {
        Step step = call.step;
        LinkedThread thread = call.thread;
        if (step.call != call || !threads.contains(thread)) {
            return false;
        }
        step.call = null;
        State next = State.UNCERTAIN;
        Outcome outcome = reply == null ? Outcome.LOST : reply.outcome;
        if (outcome == Outcome.ACCEPTED && matches(call, reply)) {
            thread.threadId = reply.threadId;
            thread.threadLink = reply.threadLink;
            next = State.ACCEPTED;
        } else if (outcome == Outcome.OFFLINE
                || outcome == Outcome.REVOKED
                || outcome == Outcome.FAILED) {
            // This attempt did nothing, but an earlier one may have.
            step.maybeDelivered = call.previouslyMaybe;
            next = State.valueOf(outcome.name());
        }
        if (step.state != State.CANCELLED) {
            step.state = next;
        }
        return save();
    }

    private static boolean matches(Call call, Reply reply) {
        return call.thread.destination.equals(reply.destination)
                && validId(reply.threadId)
                && validLink(reply.threadLink)
                && (call.threadId.isEmpty() || call.threadId.equals(reply.threadId));
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[\\x21-\\x7e]{1,512}");
    }

    private static boolean validLink(String link) {
        return link != null && link.matches("t3-thread://[\\x21-\\x7e]{1,2048}");
    }

    /**
     * Stops local tracking and any call that has not started. It cannot recall a request that
     * reached the host, so check {@link Step#maybeDelivered}. Returns false if not saved.
     */
    public boolean cancel(LinkedThread thread) {
        require(thread);
        Step step = thread.latest();
        if (step.closed()) {
            return true;
        }
        if (step.call != null && step.call.claimed.compareAndSet(false, true)) {
            step.maybeDelivered = step.call.previouslyMaybe;
            step.call = null;
        }
        step.state = State.CANCELLED;
        return save();
    }

    /** Removes local history after the latest step is accepted or cancelled. */
    public boolean forget(LinkedThread thread) {
        require(thread);
        if (!thread.latest().closed()) {
            throw new IllegalStateException("Cancel the pending request first");
        }
        threads.remove(thread);
        return save();
    }

    private void require(LinkedThread thread) {
        if (!threads.contains(thread)) {
            throw new IllegalArgumentException("Unknown linked thread");
        }
    }

    private boolean save() {
        Map<String, String> values = new HashMap<>();
        values.put("count", String.valueOf(threads.size()));
        for (int i = 0; i < threads.size(); i++) {
            LinkedThread thread = threads.get(i);
            String key = i + ".";
            values.put(key + "environment", thread.destination.environmentId);
            values.put(key + "project", thread.destination.projectId);
            values.put(key + "quote", thread.quote.text);
            values.put(key + "permalink", thread.quote.permalink);
            values.put(key + "thread", thread.threadId);
            values.put(key + "link", thread.threadLink);
            values.put(key + "count", String.valueOf(thread.steps.size()));
            for (int j = 0; j < thread.steps.size(); j++) {
                Step step = thread.steps.get(j);
                String item = key + j + ".";
                values.put(item + "request", step.requestId);
                values.put(item + "instruction", step.instruction);
                values.put(item + "state", step.state.name());
                values.put(item + "maybe", String.valueOf(step.maybeDelivered));
                values.put(item + "session", step.sessionId);
            }
        }
        return store.save(values);
    }

    private void restore(Map<String, ?> values) {
        if (values.isEmpty()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        int count = count(values, "count", 0, MAX_THREADS);
        for (int i = 0; i < count; i++) {
            String key = i + ".";
            Destination destination =
                    new Destination(
                            read(values, key + "environment"), read(values, key + "project"));
            LinkedThread thread =
                    new LinkedThread(
                            destination,
                            new Quote(
                                    read(values, key + "quote"), read(values, key + "permalink")));
            thread.threadId = read(values, key + "thread");
            thread.threadLink = read(values, key + "link");
            int steps = count(values, key + "count", 1, MAX_STEPS);
            for (int j = 0; j < steps; j++) {
                String item = key + j + ".";
                Step step =
                        new Step(
                                read(values, item + "request"), read(values, item + "instruction"));
                step.state = State.valueOf(read(values, item + "state"));
                step.sessionId = read(values, item + "session");
                String maybe = read(values, item + "maybe");
                step.maybeDelivered = maybe.equals("true");
                valid(step.maybeDelivered || maybe.equals("false"));
                valid(!step.maybeDelivered || !step.sessionId.isEmpty());
                valid(
                        step.maybeDelivered
                                || !(step.state == State.SENDING
                                        || step.state == State.UNCERTAIN
                                        || step.state == State.ACCEPTED));
                valid(seen.add(step.requestId));
                valid(j == steps - 1 || step.closed());
                if (step.state == State.SENDING) {
                    // The process ended before a reply was saved.
                    step.state = State.UNCERTAIN;
                }
                thread.steps.add(step);
            }
            State launch = thread.steps.get(0).state;
            boolean bound = validId(thread.threadId) && validLink(thread.threadLink);
            valid(bound || (thread.threadId.isEmpty() && thread.threadLink.isEmpty()));
            valid(launch == State.ACCEPTED ? bound : steps == 1);
            valid(!bound || launch == State.ACCEPTED || launch == State.CANCELLED);
            threads.add(thread);
        }
    }

    private static int count(Map<String, ?> values, String key, int min, int max) {
        int value = Integer.parseInt(read(values, key));
        valid(value >= min && value <= max);
        return value;
    }

    private static String read(Map<String, ?> values, String key) {
        Object value = values.get(key);
        valid(value instanceof String);
        return (String) value;
    }

    private static void valid(boolean ok) {
        if (!ok) {
            throw new IllegalArgumentException("Malformed linked thread data");
        }
    }
}
