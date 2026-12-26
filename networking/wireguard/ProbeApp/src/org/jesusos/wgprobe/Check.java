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
        NORMAL("normal", Reply.OK),
        DOWN_A("down-a", Reply.OK),
        DOWN_B("down-b", Reply.NO_ROUTE),
        SILENT_B("silent-b", Reply.TIMEOUT);

        private final String argument;
        final Reply expectedB;

        Scenario(String argument, Reply expectedB) {
            this.argument = argument;
            this.expectedB = expectedB;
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
        OTHER_DOWN("DOWN"),
        ERROR("ERROR");

        /** Reported status. All connection failures share DOWN. */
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

    /** Replies from the last round that ran. */
    final EnumMap<Target, Reply> replies = new EnumMap<>(Target.class);

    /** Failed connections to each peer over all rounds that ran, at most two per round. */
    int timeoutsA;

    int noRoutesA;
    int timeoutsB;
    int noRoutesB;

    boolean run(Client client, Scenario scenario) throws InterruptedException {
        List<Callable<Reply>> requests = new ArrayList<>();
        for (Target target : Target.values()) {
            requests.add(() -> client.get(target));
        }
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        try {
            for (int round = 1; round <= ROUNDS; round++) {
                if (round > 1) {
                    Thread.sleep(500);
                }
                request(pool, requests);
                if (replies.containsValue(Reply.ERROR)) {
                    return false;
                }
                boolean upA = up(Target.A4) && up(Target.A6);
                boolean matchesB =
                        replies.get(Target.B4) == scenario.expectedB
                                && replies.get(Target.B6) == scenario.expectedB;
                if (scenario == Scenario.DOWN_A) {
                    // A must stay down and B must keep working in every round.
                    if (up(Target.A4) || up(Target.A6) || !matchesB) {
                        return false;
                    }
                } else if (scenario == Scenario.NORMAL) {
                    if (upA && matchesB) {
                        return true;
                    }
                } else if (!upA || !matchesB) {
                    // A must stay up and both B families must fail as specified in every round.
                    return false;
                }
            }
            return scenario != Scenario.NORMAL;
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
            }
        }
    }

    private boolean up(Target target) {
        return replies.get(target) == Reply.OK;
    }
}
