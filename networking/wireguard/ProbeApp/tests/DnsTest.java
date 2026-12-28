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

    /** Runs every combination of replies. Only the exact expected one may pass. */
    private static void exhaustive(Scenario scenario, Reply a, Reply b) {
        // Reusing the object also proves that every counter restarts.
        Dns dns = new Dns();
        int passes = 0;
        for (Reply a4 : Reply.values()) {
            for (Reply a6 : Reply.values()) {
                for (Reply b4 : Reply.values()) {
                    for (Reply b6 : Reply.values()) {
                        Reply[] script = {a4, a6, b4, b6};
                        boolean passed = dns.run(scenario, target -> script[target.ordinal()]);
                        check(passed == (a4 == a && a6 == a && b4 == b && b6 == b));
                        if (passed) passes++;
                        check(dns.timeoutsA == count(Reply.TIMEOUT, a4, a6));
                        check(dns.noRoutesA == count(Reply.NO_ROUTE, a4, a6));
                        check(dns.timeoutsB == count(Reply.TIMEOUT, b4, b6));
                        check(dns.noRoutesB == count(Reply.NO_ROUTE, b4, b6));
                        // An unexpected reply shows as an error, on its own address only.
                        for (Target target : Target.values()) {
                            Reply reply = script[target.ordinal()];
                            Reply expected = target.peerA() ? a : b;
                            check(
                                    dns.replies.get(target)
                                            == (reply == expected ? reply : Reply.ERROR));
                        }
                    }
                }
            }
        }
        check(passes == 1);
    }

    private static int count(Reply kind, Reply v4, Reply v6) {
        return (v4 == kind ? 1 : 0) + (v6 == kind ? 1 : 0);
    }

    public static void main(String[] args) {
        classifyFailures();
        exhaustive(Scenario.NORMAL, Reply.OK, Reply.OK);
        exhaustive(Scenario.DOWN_A, Reply.NO_ROUTE, Reply.OK);
        exhaustive(Scenario.SILENT_A, Reply.TIMEOUT, Reply.OK);
        exhaustive(Scenario.DOWN_B, Reply.OK, Reply.NO_ROUTE);
        exhaustive(Scenario.SILENT_B, Reply.OK, Reply.TIMEOUT);
        exhaustive(Scenario.DENIED_ALL, Reply.NO_ROUTE, Reply.NO_ROUTE);
        System.out.println("DNS probe tests passed");
    }
}
