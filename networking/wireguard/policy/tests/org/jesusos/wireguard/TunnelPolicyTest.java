package org.jesusos.wireguard;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jesusos.wireguard.TunnelPolicy.Action;
import org.jesusos.wireguard.TunnelPolicy.Attempt;
import org.jesusos.wireguard.TunnelPolicy.Capture;
import org.jesusos.wireguard.TunnelPolicy.Config;
import org.jesusos.wireguard.TunnelPolicy.Decision;
import org.jesusos.wireguard.TunnelPolicy.DnsMode;
import org.jesusos.wireguard.TunnelPolicy.State;
import org.jesusos.wireguard.TunnelPolicy.Status;

/** Host-only tests with numeric fixture data and no name service or network access. */
public final class TunnelPolicyTest {
    private static final Config EXIT = config("exit", "0.0.0.0/0", "::/0");
    private static final Config LAB =
            new Config(
                    "lab",
                    List.of("10.20.0.0/16", "fd10:20::/48"),
                    List.of("10.20.0.53", "fd10:20::53"));

    private static Config config(String id, String... cidrs) {
        return new Config(id, List.of(cidrs), List.of());
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void route(TunnelPolicy policy, String ip, Action action, String id) {
        Decision decision = policy.route(ip);
        check(decision.action == action && Objects.equals(decision.id, id));
        check((decision.attempt != null) == (action == Action.FORWARD));
    }

    private static void routing() {
        for (boolean defaultFirst : new boolean[] {true, false}) {
            TunnelPolicy policy = new TunnelPolicy();
            check(policy.online(policy.start(defaultFirst ? EXIT : LAB)));
            check(policy.online(policy.start(defaultFirst ? LAB : EXIT)));
            Attempt third = policy.start(config("third", "10.20.128.0/17", "fd10:20:0:8000::/49"));
            route(policy, "10.20.128.0", Action.DROP, "third");
            check(policy.online(third));
            route(policy, "10.20.127.255", Action.FORWARD, "lab");
            route(policy, "10.20.128.0", Action.FORWARD, "third");
            route(policy, "10.21.0.0", Action.FORWARD, "exit");
            route(policy, "fd10:20:0:7fff:ffff:ffff:ffff:ffff", Action.FORWARD, "lab");
            route(policy, "FD10:20:0:8000::1", Action.FORWARD, "third");
            route(policy, "fd10:20:1::1", Action.FORWARD, "exit");
            check(policy.route("10.20.128.1").attempt == third);
            for (Config tunnel : policy.active()) {
                for (InetAddress dns : tunnel.resolvers)
                    check(policy.route(dns).id.equals(tunnel.id));
            }
        }
    }

    private static void prefixBoundaries() throws Exception {
        for (int width : new int[] {32, 128}) {
            for (int bits = 0; bits <= width; bits++) {
                TunnelPolicy policy = new TunnelPolicy();
                String base = width == 32 ? "0.0.0.0/" : "::/";
                check(policy.online(policy.start(config("test", base + bits))));
                byte[] address = new byte[width / 8];
                // Flip the first host bit and the final network bit independently.
                if (bits < width) address[bits / 8] = (byte) (128 >>> (bits % 8));
                check(policy.route(InetAddress.getByAddress(address)).action == Action.FORWARD);
                if (bits > 0) {
                    address[(bits - 1) / 8] = (byte) (128 >>> ((bits - 1) % 8));
                    check(policy.route(InetAddress.getByAddress(address)).action == Action.BYPASS);
                }
                route(
                        policy,
                        width == 32 ? "::1" : "10.0.0.1",
                        bits == 0 ? Action.DROP : Action.BYPASS,
                        null);
            }
        }
        TunnelPolicy mapped = new TunnelPolicy();
        mapped.online(mapped.start(config("v6", "::ffff:192.0.2.1/128")));
        route(mapped, "::ffff:c000:201", Action.FORWARD, "v6");
        route(mapped, "192.0.2.1", Action.BYPASS, null);
    }

    private static void invalidInputs() {
        TunnelPolicy policy = new TunnelPolicy();
        for (String input :
                List.of(
                        "",
                        "localhost",
                        "resolver.invalid",
                        "127.1",
                        "001.2.3.4",
                        "1.2.3.256",
                        "1.2.3.4 ",
                        "1.2.3.4.",
                        "1.2.+3.4",
                        "[::1]",
                        "fe80::1%wlan0",
                        "1::2::3",
                        "1:2:3",
                        "1:2:3:4:5:6:7:8::",
                        "1:2:3:4:5:6:7:8:9",
                        "12345::",
                        ":::1",
                        "1::2:",
                        "::ffff:192.0.2.01",
                        "1.2.3.4::")) {
            rejects(IllegalArgumentException.class, () -> policy.route(input));
        }
        for (String cidr :
                List.of(
                        "10.0.0.1",
                        "10.0.0.1/24",
                        "10.0.0.0/08",
                        "10.0.0.0/-1",
                        "10.0.0.0/33",
                        "fd00::/129",
                        "fd00::1/48",
                        "::/0/0",
                        "hostname.invalid/32")) {
            rejects(IllegalArgumentException.class, () -> config("bad", cidr));
        }
        rejects(IllegalArgumentException.class, () -> config("empty"));
        rejects(IllegalArgumentException.class, () -> config("", "::/0"));
        rejects(IllegalArgumentException.class, () -> config("dup", "fd00::/8", "FD00:0::/8"));
        for (String dns : List.of("resolver.invalid", "10.21.0.53", "fd10:21::53")) {
            rejects(
                    IllegalArgumentException.class,
                    () -> new Config("bad", LAB.allowedIps, List.of(dns)));
        }
        rejects(
                IllegalArgumentException.class,
                () -> new Config("dup", LAB.allowedIps, List.of("fd10:20::53", "fd10:20:0::53")));
        for (String dns :
                List.of(
                        "0.0.0.0",
                        "::1",
                        "127.0.0.1",
                        "ff02::1",
                        "224.0.0.1",
                        "169.254.1.53",
                        "fe80::53",
                        "255.255.255.255",
                        "::ffff:192.0.2.53")) {
            rejects(
                    IllegalArgumentException.class,
                    () -> new Config("dns", EXIT.allowedIps, List.of(dns)));
        }
    }

    private static void conflicts() {
        TunnelPolicy policy = new TunnelPolicy();
        policy.online(policy.start(LAB));
        for (Config conflict :
                List.of(
                        config("lab", "192.0.2.0/24"),
                        config("other", "192.0.2.0/24", "10.20.0.0/16"),
                        config("other", "fd10:20:0::/48"),
                        config("steal", "10.20.0.53/32"),
                        config("steal", "fd10:20::/64"),
                        new Config("dup", List.of("10.0.0.0/8"), List.of("10.20.0.53")))) {
            rejects(IllegalArgumentException.class, () -> policy.start(conflict));
            check(policy.active().equals(List.of(LAB)));
            route(policy, "192.0.2.1", Action.BYPASS, null);
            route(policy, "10.20.0.53", Action.FORWARD, "lab");
        }
        policy.start(config("one", "0.0.0.0/0"));
        rejects(IllegalArgumentException.class, () -> policy.start(config("two", "0.0.0.0/0")));
        rejects(IllegalArgumentException.class, () -> policy.start(config("two", "::/0")));
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("two", "128.0.0.0/1", "0.0.0.0/1")));
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("two", "::/2", "4000::/2", "8000::/1")));
        // Overlaps with the same owner must not be double counted as a default.
        check(
                policy.online(
                        policy.start(config("partial", "0.0.0.0/2", "0.0.0.0/1", "64.0.0.0/2"))));
        check(policy.stop("one"));
        check(policy.stop("partial"));
        policy.start(EXIT);
    }

    private static void defaultCapture() {
        for (Config only :
                List.of(
                        config("v4", "0.0.0.0/0"),
                        config("v4", "128.0.0.0/1", "0.0.0.0/1"),
                        config("v6", "::/0"),
                        config("v6", "8000::/1", "::/2", "4000::/2"))) {
            TunnelPolicy policy = new TunnelPolicy();
            boolean four = only.id.equals("v4");
            String outside = four ? "2001:db8::1" : "192.0.2.1";
            String sibling = four ? "fd10:20::1" : "10.20.1.1";
            Attempt initial = policy.start(only);
            Capture plan = policy.capture();
            check(plan.reserved.equals(List.of(only)) && plan.prefixes.equals(EXIT.prefixes));
            check(plan.dnsMode == DnsMode.BLOCK && plan.dnsOwner == null);
            rejects(UnsupportedOperationException.class, () -> plan.prefixes.clear());
            route(policy, outside, Action.DROP, null);
            check(policy.online(initial) && !policy.accepts(initial, NumericIp.parse(outside)));
            policy.online(policy.start(LAB));
            route(policy, outside, Action.DROP, null);
            route(policy, sibling, Action.FORWARD, "lab");
            check(policy.fail(initial));
            route(policy, outside, Action.DROP, null);
            route(policy, sibling, Action.FORWARD, "lab");
            check(policy.stop(only.id));
            route(policy, outside, Action.BYPASS, null);
            check(policy.capture().prefixes.equals(LAB.prefixes));
        }

        TunnelPolicy together = new TunnelPolicy();
        together.start(config("first", "0.0.0.0/1"));
        route(together, "2001:db8::1", Action.BYPASS, null);
        together.start(config("second", "128.0.0.0/1"));
        route(together, "2001:db8::1", Action.DROP, null);
        check(together.capture().prefixes.equals(EXIT.prefixes));
        check(together.capture().dnsMode == DnsMode.BLOCK);
        check(together.stop("first"));
        route(together, "2001:db8::1", Action.BYPASS, null);
    }

    private static void dnsOwnership() {
        TunnelPolicy policy = new TunnelPolicy();
        check(policy.capture().dnsMode == DnsMode.SYSTEM);
        policy.online(policy.start(config("other", "172.18.0.0/16")));
        check(policy.capture().dnsMode == DnsMode.SYSTEM);
        Attempt lab = policy.start(LAB);
        Capture plan = policy.capture();
        check(plan.dnsMode == DnsMode.TUNNEL && plan.dnsOwner == LAB);
        Config second = new Config("second", List.of("192.0.2.0/24"), List.of("192.0.2.53"));
        rejects(IllegalArgumentException.class, () -> policy.start(second));
        check(policy.online(lab) && policy.fail(lab));
        rejects(IllegalArgumentException.class, () -> policy.start(second));
        check(policy.capture() == plan && policy.block("lab"));
        rejects(IllegalArgumentException.class, () -> policy.start(second));
        check(policy.capture() == plan && policy.stop("lab"));
        check(policy.capture().dnsMode == DnsMode.SYSTEM);
        policy.start(second);
        check(policy.capture().dnsOwner == second);
    }

    private static void sourceOwnership() {
        TunnelPolicy policy = new TunnelPolicy();
        Attempt exit = policy.start(EXIT);
        check(policy.online(exit));
        Attempt lab = policy.start(LAB);
        InetAddress source = NumericIp.parse("10.20.0.1");
        InetAddress source6 = NumericIp.parse("fd10:20::1");
        check(!policy.accepts(lab, source) && !policy.accepts(exit, source));
        check(policy.online(lab));
        check(policy.accepts(lab, source) && policy.accepts(lab, source6));
        check(!policy.accepts(exit, source) && !policy.accepts(exit, source6));
        check(!policy.accepts(lab, NumericIp.parse("192.0.2.1")));
        check(policy.accepts(exit, NumericIp.parse("192.0.2.1")));
        Attempt connecting = policy.restart("lab");
        Attempt replacement = policy.restart("lab");
        check(!policy.online(connecting) && !policy.accepts(lab, source));
        check(policy.online(replacement) && policy.accepts(replacement, source));
        check(!policy.accepts(lab, source) && !policy.accepts(connecting, source));
        check(policy.fail(replacement));
        check(!policy.accepts(replacement, source) && !policy.accepts(exit, source));
        check(!policy.accepts(null, source) && !policy.accepts(exit, null));
        policy.revoke();
        check(!policy.accepts(exit, NumericIp.parse("192.0.2.1")));
    }

    private static void failedReservations() {
        TunnelPolicy policy = new TunnelPolicy();
        Attempt lab = policy.start(LAB);
        policy.online(lab);
        Attempt nested = policy.start(config("sibling", "10.20.1.0/24"));
        check(policy.online(nested) && policy.fail(lab));
        Config claim = config("new", "10.20.2.0/24");
        rejects(IllegalArgumentException.class, () -> policy.start(claim));
        route(policy, "10.20.1.1", Action.FORWARD, "sibling");
        route(policy, "10.20.2.1", Action.DROP, "lab");
        Attempt retry = policy.retry("lab");
        rejects(IllegalArgumentException.class, () -> policy.start(claim));
        check(policy.online(retry) && policy.online(policy.start(claim)));
        route(policy, "10.20.2.1", Action.FORWARD, "new");
    }

    private static void lifecycle() {
        TunnelPolicy policy = new TunnelPolicy();
        Attempt lab = policy.start(LAB);
        route(policy, "10.20.1.2", Action.DROP, "lab");
        check(!policy.record(lab, 1, 2));
        check(policy.fail(lab));
        route(policy, "10.20.1.2", Action.DROP, "lab");
        Attempt exit = policy.start(EXIT);
        check(policy.online(exit));
        route(policy, "fd10:20::53", Action.DROP, "lab");
        check(!policy.online(lab));
        Attempt next = policy.retry("lab");
        check(!policy.online(lab) && !policy.fail(lab));
        route(policy, "10.20.0.53", Action.DROP, "lab");
        check(policy.online(next) && !policy.online(next));
        check(policy.fail(next) && !policy.fail(next));
        route(policy, "10.20.0.53", Action.DROP, "lab");
        route(policy, "192.0.2.53", Action.FORWARD, "exit");
        check(policy.block("lab") && !policy.block("lab"));
        check(policy.status("lab").state == State.BLOCKED);
        rejects(IllegalStateException.class, () -> policy.retry("lab"));
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("steal", "10.20.0.0/16")));
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("steal", "10.20.1.0/24")));
        route(policy, "10.20.1.2", Action.DROP, "lab");
        check(!policy.online(next) && !policy.fail(next));
        check(policy.stop("lab") && !policy.stop("lab"));
        route(policy, "10.20.1.2", Action.FORWARD, "exit");
        check(policy.status("lab").state == State.STOPPED);
        Attempt again = policy.start(LAB);
        check(!policy.online(next) && policy.online(again));
        check(policy.block("exit"));
        route(policy, "192.0.2.53", Action.DROP, "exit");
        route(policy, "10.20.1.2", Action.FORWARD, "lab");
        policy.revoke();
        check(!policy.online(again) && !policy.record(again, 1, 1));
        check(policy.active().isEmpty());
        route(policy, "10.20.1.2", Action.DROP, null);
        rejects(IllegalStateException.class, () -> policy.start(LAB));
    }

    private static void restartWithNestedReservations() {
        TunnelPolicy policy = new TunnelPolicy();
        policy.online(policy.start(EXIT));
        Attempt lab = policy.start(LAB);
        check(policy.online(lab));
        policy.online(policy.start(config("nested", "10.20.1.0/24", "fd10:20:0:1::/64")));
        List<Config> captured = policy.active();
        check(policy.block("nested") && policy.block("lab"));
        Attempt next = policy.restart("lab");
        check(next != lab && policy.active().equals(captured));
        check(!policy.online(lab) && !policy.fail(lab));
        route(policy, "10.20.2.1", Action.DROP, "lab");
        route(policy, "fd10:20:0:1::1", Action.DROP, "nested");
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("claim", "10.20.2.1/32")));
        check(policy.fail(next));
        rejects(IllegalStateException.class, () -> policy.restart("lab"));
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("claim", "10.20.2.1/32")));
        Attempt retry = policy.retry("lab");
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("claim", "10.20.2.1/32")));
        check(policy.online(retry));
        route(policy, "10.20.2.1", Action.FORWARD, "lab");
        route(policy, "10.20.1.1", Action.DROP, "nested");
        rejects(
                IllegalArgumentException.class,
                () -> policy.start(config("claim", "10.20.1.1/32")));
        check(policy.online(policy.restart("nested")));
        route(policy, "10.20.1.1", Action.FORWARD, "nested");
        check(policy.active().equals(captured));
        policy.revoke();
        rejects(IllegalStateException.class, () -> policy.restart("lab"));
    }

    private static void snapshotsAndCounters() throws Exception {
        List<String> routes = new ArrayList<>(LAB.allowedIps);
        List<String> servers = new ArrayList<>(LAB.dnsServers);
        Config lab = new Config("lab", routes, servers);
        routes.clear();
        servers.clear();
        check(lab.allowedIps.equals(LAB.allowedIps) && lab.dnsServers.equals(LAB.dnsServers));
        TunnelPolicy policy = new TunnelPolicy();
        Attempt first = policy.start(lab);
        check(policy.online(first));
        List<Config> previous = policy.active();
        Attempt exit = policy.start(EXIT);
        check(previous.size() == 1 && policy.online(exit));
        rejects(UnsupportedOperationException.class, () -> previous.clear());
        rejects(UnsupportedOperationException.class, () -> lab.prefixes.clear());
        TunnelPolicy other = new TunnelPolicy();
        check(other.online(other.start(lab)) && !other.record(first, 3, 5));
        check(policy.record(first, 1, 2) && policy.record(exit, 4, 5));
        Status original = policy.status("lab");
        check(policy.fail(first));
        Attempt retry = policy.retry("lab");
        check(policy.online(retry) && !policy.record(first, 7, 10));
        check(!policy.record(first, -1, -1));
        rejects(IllegalArgumentException.class, () -> policy.record(retry, -1, 1));
        rejects(ArithmeticException.class, () -> policy.record(retry, 100, Long.MAX_VALUE));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> updates = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                updates.add(
                        pool.submit(
                                () -> {
                                    for (int n = 0; n < 1000; n++)
                                        check(policy.record(retry, 1, 2));
                                }));
            }
            for (Future<?> update : updates) update.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        check(original.txBytes == 1 && original.rxBytes == 2);
        check(policy.status("lab").txBytes == 2001 && policy.status("lab").rxBytes == 4002);
        check(policy.status("exit").txBytes == 4 && policy.status("exit").rxBytes == 5);
        check(other.status("lab").txBytes == 0 && other.status("lab").rxBytes == 0);
    }

    public static void main(String[] args) throws Exception {
        routing();
        prefixBoundaries();
        invalidInputs();
        conflicts();
        defaultCapture();
        dnsOwnership();
        sourceOwnership();
        failedReservations();
        lifecycle();
        restartWithNestedReservations();
        snapshotsAndCounters();
        System.out.println(
                "PASS: dual-stack capture, all prefix lengths, DNS, source ownership, conflicts, restarts, reservations, counters");
    }
}
