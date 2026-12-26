package org.jesusos.wgprobe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import org.jesusos.wgprobe.Check.Reply;
import org.jesusos.wgprobe.Check.Scenario;
import org.jesusos.wgprobe.Check.Target;

/** Scripted DNS outcomes and exception chains only. Opens no sockets. */
public final class DnsTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void classifyFailures() {
        Throwable unreachable = new Exception();
        Throwable wrapped = new UncheckedIOException(new IOException(unreachable));
        for (Throwable error : new Throwable[] {new NoRouteToHostException(), wrapped}) {
            check(Dns.failure(error, false, e -> e == unreachable) == Reply.NO_ROUTE);
            check(Dns.failure(error, true, e -> e == unreachable) == Reply.ERROR);
        }
        check(Dns.failure(new SocketTimeoutException(), true, e -> false) == Reply.TIMEOUT);
        check(Dns.failure(new SocketTimeoutException(), false, e -> false) == Reply.ERROR);
        // Neither message text nor a generic connection failure proves that the route blocked.
        for (Throwable error :
                new Throwable[] {
                    wrapped,
                    new ConnectException("EHOSTUNREACH"),
                    new PortUnreachableException(),
                    new IOException("ENETUNREACH")
                }) {
            check(Dns.failure(error, true, e -> false) == Reply.ERROR);
            check(Dns.failure(error, false, e -> false) == Reply.ERROR);
        }
    }

    private static void round(
            Scenario scenario, Reply a4, Reply a6, boolean expected, int timeouts, int noRoutes) {
        Dns dns = new Dns();
        boolean passed =
                dns.run(
                        scenario,
                        target -> {
                            if (target == Target.A4) return a4;
                            if (target == Target.A6) return a6;
                            return Reply.OK;
                        });
        check(passed == expected);
        check(dns.timeoutsA == timeouts && dns.noRoutesA == noRoutes);
        check(dns.timeoutsB == 0 && dns.noRoutesB == 0);
        check(dns.replies.get(Target.B4) == Reply.OK && dns.replies.get(Target.B6) == Reply.OK);
        if (passed) {
            String status = scenario == Scenario.DOWN_A ? "DOWN" : "OK";
            check(dns.replies.get(Target.A4).status.equals(status));
            check(dns.replies.get(Target.A6).status.equals(status));
        }
    }

    /** Both B queries must fail in the specified way, and both A queries must succeed. */
    private static void downB(Scenario scenario, Reply expectedB) {
        boolean silent = expectedB == Reply.TIMEOUT;
        Dns dns = new Dns();
        // Reusing the object also proves that every counter restarts.
        for (int i = 0; i < 2; i++) {
            check(dns.run(scenario, target -> target.peerA() ? Reply.OK : expectedB));
            check(dns.timeoutsA == 0 && dns.noRoutesA == 0);
            check(dns.timeoutsB == (silent ? 2 : 0) && dns.noRoutesB == (silent ? 0 : 2));
            for (Target target : Target.values()) {
                check(dns.replies.get(target).status.equals(target.peerA() ? "OK" : "DOWN"));
            }
        }
        for (Target odd : Target.values()) {
            for (Reply reply : Reply.values()) {
                if (reply == (odd.peerA() ? Reply.OK : expectedB)) continue;
                check(
                        !dns.run(
                                scenario,
                                target -> {
                                    if (target == odd) return reply;
                                    return target.peerA() ? Reply.OK : expectedB;
                                }));
                check(dns.replies.get(odd) == Reply.ERROR);
                int timeout = reply == Reply.TIMEOUT ? 1 : 0;
                int noRoute = reply == Reply.NO_ROUTE ? 1 : 0;
                check(dns.timeoutsA == (odd.peerA() ? timeout : 0));
                check(dns.noRoutesA == (odd.peerA() ? noRoute : 0));
                if (odd.peerA()) {
                    check(dns.timeoutsB == (silent ? 2 : 0));
                    check(dns.noRoutesB == (silent ? 0 : 2));
                } else {
                    check(dns.timeoutsB == (silent ? 1 : timeout));
                    check(dns.noRoutesB == (silent ? noRoute : 1));
                }
            }
        }
        Reply opposite = silent ? Reply.NO_ROUTE : Reply.TIMEOUT;
        check(!dns.run(scenario, target -> target.peerA() ? Reply.OK : opposite));
        check(dns.timeoutsB == (silent ? 0 : 2) && dns.noRoutesB == (silent ? 2 : 0));
    }

    public static void main(String[] args) {
        classifyFailures();
        round(Scenario.NORMAL, Reply.OK, Reply.OK, true, 0, 0);
        round(Scenario.DOWN_A, Reply.TIMEOUT, Reply.TIMEOUT, true, 2, 0);
        round(Scenario.DOWN_A, Reply.NO_ROUTE, Reply.NO_ROUTE, true, 0, 2);
        round(Scenario.DOWN_A, Reply.TIMEOUT, Reply.NO_ROUTE, false, 1, 1);
        round(Scenario.DOWN_A, Reply.OK, Reply.TIMEOUT, false, 1, 0);
        round(Scenario.DOWN_A, Reply.NO_ROUTE, Reply.ERROR, false, 0, 1);
        round(Scenario.DOWN_A, Reply.OTHER_DOWN, Reply.OTHER_DOWN, false, 0, 0);
        round(Scenario.NORMAL, Reply.TIMEOUT, Reply.OK, false, 1, 0);
        round(Scenario.NORMAL, Reply.OK, Reply.NO_ROUTE, false, 0, 1);

        // A failure of either B family fails the round without incrementing the A counters.
        for (Target broken : new Target[] {Target.B4, Target.B6}) {
            Dns dns = new Dns();
            check(
                    !dns.run(
                            Scenario.DOWN_A,
                            target -> {
                                if (target == broken) return Reply.TIMEOUT;
                                return target == Target.A4 || target == Target.A6
                                        ? Reply.NO_ROUTE
                                        : Reply.OK;
                            }));
            check(dns.replies.get(broken) == Reply.ERROR);
            check(dns.timeoutsA == 0 && dns.noRoutesA == 2);
            check(dns.timeoutsB == 1 && dns.noRoutesB == 0);
        }
        downB(Scenario.DOWN_B, Reply.NO_ROUTE);
        downB(Scenario.SILENT_B, Reply.TIMEOUT);
        System.out.println("DNS probe tests passed");
    }
}
