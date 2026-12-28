package org.jesusos.assistant.fixture.linked;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SIMULATION. An in-memory host for tests and demos. It opens no connection and runs nothing. */
public final class SimulatedT3 implements T3Transport {
    public enum Fault {
        NONE,
        /** The host acts, but its reply is lost. */
        DROP_REPLY,
        /** The request itself is lost. The client cannot tell this from DROP_REPLY. */
        DROP_REQUEST,
        /** The request stays in flight until {@link #deliverDelayed}. */
        DELAY
    }

    static final class HostThread {
        final Destination destination;
        final String id;
        final List<String> messages = new ArrayList<>();

        HostThread(Destination destination, String id) {
            this.destination = destination;
            this.id = id;
        }
    }

    private final Set<Destination> projects = new HashSet<>();
    private final Set<String> links = new HashSet<>();
    private final Set<String> offline = new HashSet<>();
    // T3 matches request IDs within one session only.
    private final Map<String, HostThread> handled = new HashMap<>();
    private final List<Runnable> delayed = new ArrayList<>();
    final List<HostThread> threads = new ArrayList<>();
    private String sessionId = "simulated-session-1";
    private Fault fault = Fault.NONE;

    public synchronized void addProject(Destination destination) {
        projects.add(destination);
        links.add(destination.environmentId);
    }

    /** Null while signed out. */
    public synchronized String sessionId() {
        return sessionId;
    }

    public synchronized void setSession(String value) {
        sessionId = value;
    }

    public synchronized void setOffline(String environmentId, boolean value) {
        if (value) {
            offline.add(environmentId);
        } else {
            offline.remove(environmentId);
        }
    }

    public synchronized void setLinked(String environmentId, boolean value) {
        if (value) {
            links.add(environmentId);
        } else {
            links.remove(environmentId);
        }
    }

    /** Applies to the next launch or follow-up the host would accept. */
    public synchronized void failNext(Fault value) {
        fault = value;
    }

    public synchronized void deliverDelayed() {
        delayed.forEach(Runnable::run);
        delayed.clear();
    }

    @Override
    public synchronized Reply launch(Launch launch) {
        Reply refusal = refuse(launch.sessionId, launch.destination);
        String key = launch.sessionId + " " + launch.requestId;
        return refusal != null
                ? refusal
                : act(
                        key,
                        () -> {
                            String id = "simulated-thread-" + (threads.size() + 1);
                            HostThread thread = new HostThread(launch.destination, id);
                            thread.messages.add(launch.message());
                            threads.add(thread);
                            handled.put(key, thread);
                        });
    }

    @Override
    public synchronized Reply find(String session, String requestId, Destination destination) {
        Reply refusal = refuse(session, destination);
        HostThread thread = handled.get(session + " " + requestId);
        if (refusal != null) {
            return refusal;
        }
        return thread == null || !thread.destination.equals(destination)
                ? Reply.of(Outcome.MISSING)
                : accepted(thread);
    }

    @Override
    public synchronized Reply send(
            String session,
            String requestId,
            Destination destination,
            String threadId,
            String instruction) {
        Reply refusal = refuse(session, destination);
        if (refusal != null) {
            return refusal;
        }
        for (HostThread thread : threads) {
            if (thread.id.equals(threadId) && thread.destination.equals(destination)) {
                String key = session + " " + requestId;
                return act(
                        key,
                        () -> {
                            thread.messages.add(instruction);
                            handled.put(key, thread);
                        });
            }
        }
        return Reply.of(Outcome.FAILED);
    }

    private Reply refuse(String session, Destination destination) {
        if (session == null || !session.equals(sessionId)) {
            return Reply.of(Outcome.REVOKED);
        }
        if (offline.contains(destination.environmentId)) {
            return Reply.of(Outcome.OFFLINE);
        }
        if (!links.contains(destination.environmentId)) {
            return Reply.of(Outcome.REVOKED);
        }
        return projects.contains(destination) ? null : Reply.of(Outcome.FAILED);
    }

    private Reply act(String key, Runnable action) {
        Fault now = fault;
        fault = Fault.NONE;
        Runnable once =
                () -> {
                    if (!handled.containsKey(key)) {
                        action.run();
                    }
                };
        if (now == Fault.DELAY) {
            delayed.add(once);
        } else if (now != Fault.DROP_REQUEST) {
            once.run();
        }
        return now == Fault.NONE ? accepted(handled.get(key)) : Reply.of(Outcome.LOST);
    }

    private static Reply accepted(HostThread thread) {
        return Reply.accepted(
                thread.destination,
                thread.id,
                "t3-thread://simulated/" + thread.destination.environmentId + "/" + thread.id);
    }
}
