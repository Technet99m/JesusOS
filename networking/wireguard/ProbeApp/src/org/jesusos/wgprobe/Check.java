package org.jesusos.wgprobe;

import java.io.IOException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Decides a scenario over several concurrent rounds. Uses no Android API, so it runs on a JVM. */
final class Check {
    static final int ROUNDS = 3;

    enum Scenario {
        NORMAL("normal", Reply.OK, Reply.OK),
        DOWN_A("down-a", Reply.NO_ROUTE, Reply.OK),
        SILENT_A("silent-a", Reply.TIMEOUT, Reply.OK),
        DOWN_B("down-b", Reply.OK, Reply.NO_ROUTE),
        SILENT_B("silent-b", Reply.OK, Reply.TIMEOUT),
        DENIED_ALL("denied-all", Reply.NO_ROUTE, Reply.NO_ROUTE);

        private final String argument;
        private final Reply expectedA;
        private final Reply expectedB;

        Scenario(String argument, Reply expectedA, Reply expectedB) {
            this.argument = argument;
            this.expectedA = expectedA;
            this.expectedB = expectedB;
        }

        /** The only reply, over HTTP and DNS, that this scenario accepts from the target. */
        Reply expected(Target target) {
            return target.peerA() ? expectedA : expectedB;
        }

        /** Returns null for a missing or unknown argument. */
        static Scenario parse(String argument) {
            for (Scenario scenario : values()) {
                if (scenario.argument.equals(argument)) {
                    return scenario;
                }
            }
            return null;
        }
    }

    enum Target {
        A4("10.73.1.1", "peer-a\n"),
        A6("[fd73:1::1]", "peer-a\n"),
        B4("10.73.2.1", "peer-b\n"),
        B6("[fd73:2::1]", "peer-b\n");

        final String url;
        final String address;
        final String expected;

        Target(String address, String expected) {
            this.address = address.replace("[", "").replace("]", "");
            url = "http://" + address + ":8080/health";
            this.expected = expected;
        }

        boolean peerA() {
            return this == A4 || this == A6;
        }
    }

    enum Reply {
        OK("OK"),
        TIMEOUT("DOWN"),
        NO_ROUTE("DOWN"),
        OTHER_DOWN("OTHER_DOWN"),
        ERROR("ERROR");

        /** An unclassified connection failure cannot satisfy an outage or a denied route. */
        final String status;

        Reply(String status) {
            this.status = status;
        }

        /** Classifies a connection failure, before any HTTP exchange. */
        static Reply down(IOException e) {
            if (e instanceof SocketTimeoutException) {
                return TIMEOUT;
            }
            // Android throws this only when connect(2) itself fails, as on an unreachable route.
            // Errors that arrive later, and refusals, become ConnectException.
            return e instanceof NoRouteToHostException ? NO_ROUTE : OTHER_DOWN;
        }
    }

    interface Client {
        Reply get(Target target) throws IOException;
    }

    /** Waits between two rounds. */
    interface Delay {
        void pause() throws InterruptedException;
    }

    private final Delay delay;

    /** Replies from the last round that ran. */
    final EnumMap<Target, Reply> replies = new EnumMap<>(Target.class);

    /** Rounds attempted, including one that failed or was interrupted. */
    int rounds;

    /** Failed connections to each peer over all rounds that ran, at most two per round. */
    int timeoutsA;

    int noRoutesA;
    int timeoutsB;
    int noRoutesB;
    int otherDownA;
    int otherDownB;

    Check() {
        this(() -> Thread.sleep(500));
    }

    /** Tests replace the delay. */
    Check(Delay delay) {
        this.delay = delay;
    }

    boolean run(Client client, Scenario scenario) throws InterruptedException {
        List<Callable<Reply>> requests = new ArrayList<>();
        for (Target target : Target.values()) {
            requests.add(() -> client.get(target));
        }
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        try {
            for (int round = 1; round <= ROUNDS; round++) {
                if (round > 1) {
                    delay.pause();
                }
                rounds = round;
                request(pool, requests);
                // The first mismatch is final. A retry could hide a brief interruption.
                if (!matches(scenario)) return false;
                // Normal needs one round. An outage or denial must also hold in every later round.
                if (scenario == Scenario.NORMAL) return true;
            }
            return true;
        } finally {
            pool.shutdownNow();
        }
    }

    private void request(ExecutorService pool, List<Callable<Reply>> requests)
            throws InterruptedException {
        replies.clear();
        List<Future<Reply>> futures = pool.invokeAll(requests, 7500, TimeUnit.MILLISECONDS);
        for (Target target : Target.values()) {
            Reply reply;
            try {
                reply = futures.get(target.ordinal()).get();
            } catch (CancellationException | ExecutionException ignored) {
                // Never report exception text or response data.
                reply = Reply.ERROR;
            }
            replies.put(target, reply);
        }
        for (Target target : Target.values()) {
            boolean peerA = target.peerA();
            if (replies.get(target) == Reply.TIMEOUT) {
                if (peerA) timeoutsA++;
                else timeoutsB++;
            } else if (replies.get(target) == Reply.NO_ROUTE) {
                if (peerA) noRoutesA++;
                else noRoutesB++;
            } else if (replies.get(target) == Reply.OTHER_DOWN) {
                if (peerA) otherDownA++;
                else otherDownB++;
            }
        }
    }

    private boolean matches(Scenario scenario) {
        for (Target target : Target.values()) {
            if (replies.get(target) != scenario.expected(target)) {
                return false;
            }
        }
        return true;
    }
}
