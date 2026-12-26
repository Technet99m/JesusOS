package org.jesusos.wgprobe;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jesusos.wgprobe.Check.Reply;
import org.jesusos.wgprobe.Check.Scenario;
import org.jesusos.wgprobe.Check.Target;

/** Scripted replies only. Opens no sockets. */
public final class CheckTest {
    private interface Script {
        Reply reply(int round, Target target) throws IOException;
    }

    private static final class Run {
        final Check check = new Check();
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
            check(check.timeoutsA == timeouts);
            check(check.noRoutesA == noRoutes);
        }

        void expectB(int timeouts, int noRoutes) {
            check(check.timeoutsB == timeouts);
            check(check.noRoutesB == noRoutes);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    /** Both B families must fail in the specified way in all three rounds. */
    private static void downB(Scenario scenario, Reply expectedB) throws InterruptedException {
        boolean silent = expectedB == Reply.TIMEOUT;
        Run passing = new Run(scenario, (round, target) -> target.peerA() ? Reply.OK : expectedB);
        passing.expect(true, 3, 0, 0);
        passing.expectB(silent ? 6 : 0, silent ? 0 : 6);
        for (Target target : Target.values()) {
            check(passing.check.replies.get(target).status.equals(target.peerA() ? "OK" : "DOWN"));
        }

        // Any other reply from one address in any single round fails at once.
        for (Target odd : Target.values()) {
            for (Reply reply : Reply.values()) {
                if (reply == (odd.peerA() ? Reply.OK : expectedB)) continue;
                for (int bad = 1; bad <= Check.ROUNDS; bad++) {
                    int badRound = bad;
                    Run run =
                            new Run(
                                    scenario,
                                    (round, target) -> {
                                        if (target == odd && round == badRound) return reply;
                                        return target.peerA() ? Reply.OK : expectedB;
                                    });
                    int timeout = reply == Reply.TIMEOUT ? 1 : 0;
                    int noRoute = reply == Reply.NO_ROUTE ? 1 : 0;
                    if (odd.peerA()) {
                        run.expect(false, bad, timeout, noRoute);
                        run.expectB(silent ? 2 * bad : 0, silent ? 0 : 2 * bad);
                    } else {
                        run.expect(false, bad, 0, 0);
                        run.expectB(silent ? 2 * bad - 1 : timeout, silent ? noRoute : 2 * bad - 1);
                    }
                }
            }
        }

        // Reject the opposite failure mode, both peers up and an outage of A.
        Run opposite =
                new Run(
                        scenario,
                        (round, target) ->
                                target.peerA()
                                        ? Reply.OK
                                        : (silent ? Reply.NO_ROUTE : Reply.TIMEOUT));
        opposite.expect(false, 1, 0, 0);
        opposite.expectB(silent ? 0 : 2, silent ? 2 : 0);
        new Run(scenario, (round, target) -> Reply.OK).expect(false, 1, 0, 0);
        new Run(scenario, (round, target) -> target.peerA() ? Reply.NO_ROUTE : Reply.OK)
                .expect(false, 1, 0, 2);
    }

    public static void main(String[] args) throws Exception {
        check(Scenario.parse("normal") == Scenario.NORMAL);
        check(Scenario.parse("down-a") == Scenario.DOWN_A);
        check(Scenario.parse("down-b") == Scenario.DOWN_B);
        check(Scenario.parse("silent-b") == Scenario.SILENT_B);
        for (String unknown :
                new String[] {null, "", "DOWN_B", "down-c", "SILENT_B", "silent-b "}) {
            check(Scenario.parse(unknown) == null);
        }
        check(Reply.down(new SocketTimeoutException()) == Reply.TIMEOUT);
        check(Reply.down(new NoRouteToHostException()) == Reply.NO_ROUTE);
        check(Reply.down(new ConnectException()) == Reply.OTHER_DOWN);
        for (Reply reply : new Reply[] {Reply.TIMEOUT, Reply.NO_ROUTE, Reply.OTHER_DOWN}) {
            check(reply.status.equals("DOWN"));
        }

        // Either B family failing in any single round fails the outage check at once.
        for (Target broken : new Target[] {Target.B4, Target.B6}) {
            for (int bad = 1; bad <= Check.ROUNDS; bad++) {
                int badRound = bad;
                Run run =
                        new Run(
                                Scenario.DOWN_A,
                                (round, target) ->
                                        target.peerA() || target == broken && round == badRound
                                                ? Reply.TIMEOUT
                                                : Reply.OK);
                run.expect(false, bad, 2 * bad, 0);
                run.expectB(1, 0);
                check(run.check.replies.get(broken).status.equals("DOWN"));
            }
        }

        new Run(Scenario.DOWN_A, (round, target) -> target.peerA() ? Reply.TIMEOUT : Reply.OK)
                .expect(true, 3, 6, 0);
        new Run(Scenario.DOWN_A, (round, target) -> target.peerA() ? Reply.NO_ROUTE : Reply.OK)
                .expect(true, 3, 0, 6);
        new Run(Scenario.DOWN_A, (round, target) -> target.peerA() ? Reply.OTHER_DOWN : Reply.OK)
                .expect(true, 3, 0, 0);
        // A answering again, on one family only, is not an outage.
        new Run(
                        Scenario.DOWN_A,
                        (round, target) ->
                                target.peerA() && (target == Target.A4 || round < 3)
                                        ? Reply.TIMEOUT
                                        : Reply.OK)
                .expect(false, 3, 5, 0);

        // Normal still allows early rounds to fail while handshakes complete.
        new Run(Scenario.NORMAL, (round, target) -> Reply.OK).expect(true, 1, 0, 0);
        new Run(Scenario.NORMAL, (round, target) -> round < 3 ? Reply.TIMEOUT : Reply.OK)
                .expect(true, 3, 4, 0);
        new Run(Scenario.NORMAL, (round, target) -> target == Target.B6 ? Reply.TIMEOUT : Reply.OK)
                .expect(false, 3, 0, 0);

        // B's failures are counted across the retries of a normal run, by kind.
        Run retried =
                new Run(
                        Scenario.NORMAL,
                        (round, target) -> {
                            if (target.peerA() || round == 3) return Reply.OK;
                            return round == 1 ? Reply.TIMEOUT : Reply.NO_ROUTE;
                        });
        retried.expect(true, 3, 0, 0);
        retried.expectB(2, 2);

        downB(Scenario.DOWN_B, Reply.NO_ROUTE);
        downB(Scenario.SILENT_B, Reply.TIMEOUT);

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
            check(run.check.replies.get(Target.A4) == Reply.ERROR);
        }
        System.out.println("WireGuard probe tests passed");
    }
}
