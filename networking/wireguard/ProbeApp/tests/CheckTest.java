package org.jesusos.wgprobe;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.jesusos.wgprobe.Check.Reply;
import org.jesusos.wgprobe.Check.Scenario;
import org.jesusos.wgprobe.Check.Target;

/** Scripted replies only. Opens no sockets. */
public final class CheckTest {
    private interface Script {
        Reply reply(int round, Target target) throws IOException;
    }

    private static final class Run {
        private int pauses;
        final Check check = new Check(() -> pauses++);
        final boolean passed;
        private volatile int round;

        Run(Scenario scenario, Script script) throws InterruptedException {
            // No request returns until all four of its round are in flight.
            CyclicBarrier together = new CyclicBarrier(Target.values().length, () -> round++);
            passed =
                    check.run(
                            target -> {
                                try {
                                    together.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException
                                        | BrokenBarrierException
                                        | TimeoutException e) {
                                    throw new IOException("Requests were not concurrent");
                                }
                                return script.reply(round, target);
                            },
                            scenario);
        }

        void expect(boolean pass, int rounds, int timeouts, int noRoutes) {
            check(passed == pass);
            check(round == rounds);
            check(check.rounds == rounds);
            check(pauses == rounds - 1);
            check(check.timeoutsA == timeouts);
            check(check.noRoutesA == noRoutes);
        }

        void expectB(int timeouts, int noRoutes) {
            check(check.timeoutsB == timeouts);
            check(check.noRoutesB == noRoutes);
        }

        void expectOtherDown(int a, int b) {
            check(check.otherDownA == a);
            check(check.otherDownB == b);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    /** Expected count of one failure kind on one peer, with at most one odd reply on it. */
    private static int count(Reply kind, Reply expected, int rounds, Reply odd) {
        int count = expected == kind ? 2 * rounds : 0;
        if (odd == null) return count;
        return count - (expected == kind ? 1 : 0) + (odd == kind ? 1 : 0);
    }

    private static void expectCounts(
            Run run, boolean pass, int rounds, Reply a, Reply b, Reply oddA, Reply oddB) {
        run.expect(
                pass,
                rounds,
                count(Reply.TIMEOUT, a, rounds, oddA),
                count(Reply.NO_ROUTE, a, rounds, oddA));
        run.expectB(count(Reply.TIMEOUT, b, rounds, oddB), count(Reply.NO_ROUTE, b, rounds, oddB));
        run.expectOtherDown(
                count(Reply.OTHER_DOWN, a, rounds, oddA), count(Reply.OTHER_DOWN, b, rounds, oddB));
    }

    /** All four requests must succeed in the first round. Later successes cannot hide a failure. */
    private static void normal() throws InterruptedException {
        Run passing = new Run(Scenario.NORMAL, (round, target) -> Reply.OK);
        expectCounts(passing, true, 1, Reply.OK, Reply.OK, null, null);

        // One address fails once and would succeed on a retry, as in OTHER_DOWN and then OK.
        for (Target odd : Target.values()) {
            for (Reply reply : Reply.values()) {
                if (reply == Reply.OK) continue;
                Run run =
                        new Run(
                                Scenario.NORMAL,
                                (round, target) -> round == 1 && target == odd ? reply : Reply.OK);
                expectCounts(
                        run,
                        false,
                        1,
                        Reply.OK,
                        Reply.OK,
                        odd.peerA() ? reply : null,
                        odd.peerA() ? null : reply);
                check(run.check.replies.get(odd) == reply);
            }
        }

        // Whole peers fail in the first round and would succeed on a retry.
        for (Reply a : Reply.values()) {
            for (Reply b : Reply.values()) {
                if (a == Reply.OK && b == Reply.OK) continue;
                Run run =
                        new Run(
                                Scenario.NORMAL,
                                (round, target) -> {
                                    if (round > 1) return Reply.OK;
                                    return target.peerA() ? a : b;
                                });
                expectCounts(run, false, 1, a, b, null, null);
            }
        }
    }

    /** Both families of each peer must reply exactly as specified in all three rounds. */
    private static void outage(Scenario scenario, Reply a, Reply b) throws InterruptedException {
        Run passing = new Run(scenario, (round, target) -> target.peerA() ? a : b);
        expectCounts(passing, true, 3, a, b, null, null);
        for (Target target : Target.values()) {
            String status = (target.peerA() ? a : b) == Reply.OK ? "OK" : "DOWN";
            check(passing.check.replies.get(target).status.equals(status));
        }

        // Any other reply from one address in any single round fails at once.
        for (Target odd : Target.values()) {
            for (Reply reply : Reply.values()) {
                if (reply == (odd.peerA() ? a : b)) continue;
                for (int bad = 1; bad <= Check.ROUNDS; bad++) {
                    int badRound = bad;
                    Run run =
                            new Run(
                                    scenario,
                                    (round, target) -> {
                                        if (target == odd && round == badRound) return reply;
                                        return target.peerA() ? a : b;
                                    });
                    expectCounts(
                            run,
                            false,
                            bad,
                            a,
                            b,
                            odd.peerA() ? reply : null,
                            odd.peerA() ? null : reply);
                    check(run.check.replies.get(odd) == reply);
                }
            }
        }

        // Every other pair of peer states fails in the first round, whichever peer is out.
        for (Reply otherA : Reply.values()) {
            for (Reply otherB : Reply.values()) {
                if (otherA == a && otherB == b) continue;
                Run run = new Run(scenario, (round, target) -> target.peerA() ? otherA : otherB);
                expectCounts(run, false, 1, otherA, otherB, null, null);
            }
        }
    }

    /** Two rounds of one failure kind and one of the other must not add up to an outage. */
    private static void mixedOutage(Scenario scenario, boolean peerA, Reply first, Reply last)
            throws InterruptedException {
        Run run =
                new Run(
                        scenario,
                        (round, target) -> {
                            if (target.peerA() != peerA) return Reply.OK;
                            return round < 3 ? first : last;
                        });
        int timeouts = first == Reply.TIMEOUT ? 4 : 2;
        int noRoutes = first == Reply.NO_ROUTE ? 4 : 2;
        run.expect(false, 3, peerA ? timeouts : 0, peerA ? noRoutes : 0);
        run.expectB(peerA ? 0 : timeouts, peerA ? 0 : noRoutes);
        run.expectOtherDown(0, 0);
    }

    /** The app's own constructor must still wait between rounds. */
    private static void realDelay() throws InterruptedException {
        AtomicInteger requests = new AtomicInteger();
        long start = System.nanoTime();
        check(
                new Check()
                        .run(
                                target -> {
                                    requests.incrementAndGet();
                                    return target.peerA() ? Reply.TIMEOUT : Reply.OK;
                                },
                                Scenario.SILENT_A));
        check(requests.get() == Check.ROUNDS * Target.values().length);
        check(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(900));
    }

    public static void main(String[] args) throws Exception {
        check(Scenario.parse("normal") == Scenario.NORMAL);
        check(Scenario.parse("down-a") == Scenario.DOWN_A);
        check(Scenario.parse("silent-a") == Scenario.SILENT_A);
        check(Scenario.parse("down-b") == Scenario.DOWN_B);
        check(Scenario.parse("silent-b") == Scenario.SILENT_B);
        check(Scenario.parse("denied-all") == Scenario.DENIED_ALL);
        for (String unknown :
                new String[] {
                    null,
                    "",
                    "DOWN_A",
                    "DOWN_B",
                    "down-c",
                    "SILENT_A",
                    "silent-a ",
                    "SILENT_B",
                    "silent-b ",
                    "DENIED_ALL",
                    "denied-all "
                }) {
            check(Scenario.parse(unknown) == null);
        }
        check(Reply.down(new SocketTimeoutException()) == Reply.TIMEOUT);
        check(Reply.down(new NoRouteToHostException()) == Reply.NO_ROUTE);
        check(Reply.down(new ConnectException()) == Reply.OTHER_DOWN);
        for (Reply reply : new Reply[] {Reply.TIMEOUT, Reply.NO_ROUTE}) {
            check(reply.status.equals("DOWN"));
        }

        check(Reply.OTHER_DOWN.status.equals("OTHER_DOWN"));

        normal();
        outage(Scenario.DOWN_A, Reply.NO_ROUTE, Reply.OK);
        outage(Scenario.SILENT_A, Reply.TIMEOUT, Reply.OK);
        outage(Scenario.DOWN_B, Reply.OK, Reply.NO_ROUTE);
        outage(Scenario.SILENT_B, Reply.OK, Reply.TIMEOUT);
        outage(Scenario.DENIED_ALL, Reply.NO_ROUTE, Reply.NO_ROUTE);
        mixedOutage(Scenario.DOWN_A, true, Reply.NO_ROUTE, Reply.TIMEOUT);
        mixedOutage(Scenario.SILENT_A, true, Reply.TIMEOUT, Reply.NO_ROUTE);
        mixedOutage(Scenario.DOWN_B, false, Reply.NO_ROUTE, Reply.TIMEOUT);
        mixedOutage(Scenario.SILENT_B, false, Reply.TIMEOUT, Reply.NO_ROUTE);
        // Four timeouts followed by two connection failures used to pass on A.
        Run partial =
                new Run(
                        Scenario.SILENT_A,
                        (round, target) -> {
                            if (!target.peerA()) return Reply.OK;
                            return round < 3 ? Reply.TIMEOUT : Reply.OTHER_DOWN;
                        });
        partial.expect(false, 3, 4, 0);
        partial.expectB(0, 0);
        partial.expectOtherDown(2, 0);
        realDelay();

        // An unexpected exception is an error in any scenario, never an outage.
        for (Scenario scenario : Scenario.values()) {
            Run run =
                    new Run(
                            scenario,
                            (round, target) -> {
                                if (target == Target.A4) throw new IOException();
                                return target.peerA() ? Reply.TIMEOUT : Reply.OK;
                            });
            run.expect(false, 1, 1, 0);
            run.expectOtherDown(0, 0);
            check(run.check.replies.get(Target.A4) == Reply.ERROR);
        }
        System.out.println("WireGuard probe tests passed");
    }
}
