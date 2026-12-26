package org.jesusos.wireguard;

import static org.jesusos.wireguard.Fixtures.check;
import static org.jesusos.wireguard.Fixtures.rejected;

import java.util.Arrays;

public final class TunnelControllerTest {
    private final Fixtures.Keys clientA = new Fixtures.Keys();
    private final Fixtures.Keys clientB = new Fixtures.Keys();
    private final Fixtures.Keys serverA = new Fixtures.Keys();
    private final Fixtures.Keys serverB = new Fixtures.Keys();
    private final FakeBackend backend = new FakeBackend();
    private final TunnelController controller = new TunnelController(backend);

    /** Two saved, disabled tunnels with independent keys, as created by peers/peer.go. */
    private TunnelControllerTest() throws ProfileException {
        backend.secret = clientA.secret;
        controller.add(TunnelProfile.parse("a", Fixtures.peerFile(clientA, serverA, 1, 1001)));
        controller.add(TunnelProfile.parse("b", Fixtures.peerFile(clientB, serverB, 2, 1002)));
    }

    private TunnelPolicy.Attempt up(String id) {
        controller.enable(id);
        backend.events.online(backend.last);
        state(id, TunnelPolicy.State.UP);
        return backend.last;
    }

    private void state(String id, TunnelPolicy.State expected) {
        check(controller.status(id).state == expected);
    }

    private TunnelPolicy.Decision route(String address) {
        return controller.route(NumericIp.parse(address));
    }

    private void action(String address, TunnelPolicy.Action expected) {
        check(route(address).action == expected);
    }

    private void calls(String... expected) {
        if (!backend.calls.equals(Arrays.asList(expected))) {
            throw new AssertionError("Unexpected backend calls " + backend.calls);
        }
        backend.calls.clear();
    }

    private void refused(Fixtures.Attempted action) {
        IllegalStateException e = rejected(IllegalStateException.class, action);
        check(e.getCause() == null && !e.toString().contains(clientA.secret));
    }

    private void runsBothIndependently() {
        TunnelPolicy.Attempt a = up("a");
        TunnelPolicy.Attempt b = up("b");
        calls("capture [a]", "start a", "capture [a, b]", "start b");
        check(backend.devices.size() == 2);
        check(!backend.devices.get(a).privateKey.matches(backend.devices.get(b).privateKey));
        check(route("10.73.1.1").attempt == a && route("fd73:1::1").attempt == a);
        check(route("10.73.2.1").attempt == b && route("fd73:2::1").attempt == b);
        action("192.0.2.1", TunnelPolicy.Action.BYPASS);
        backend.events.traffic(a, 3, 4);
        backend.events.traffic(b, 50, 60);
        check(controller.status("a").txBytes == 3 && controller.status("b").rxBytes == 60);

        backend.fail(a);
        state("a", TunnelPolicy.State.FAILED);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        check(route("10.73.2.1").attempt == b);
        controller.retry("a");
        calls("start a");
        TunnelPolicy.Attempt again = backend.last;
        check(again != a);
        action("10.73.1.1", TunnelPolicy.Action.DROP);

        // Late reports for the old device cannot affect the new one.
        backend.events.online(a);
        state("a", TunnelPolicy.State.CONNECTING);
        backend.events.online(again);
        backend.events.failed(a);
        backend.events.traffic(a, 1000, 1000);
        state("a", TunnelPolicy.State.UP);
        check(controller.status("a").txBytes == 3 && route("10.73.1.1").attempt == again);

        check(controller.disable("a") && !controller.disable("a"));
        calls("stop a", "capture [b]");
        check(backend.devices.size() == 1 && route("10.73.2.1").attempt == b);
        action("10.73.1.1", TunnelPolicy.Action.BYPASS);
        backend.events.online(again);
        state("a", TunnelPolicy.State.STOPPED);

        // Disabling and enabling again is also a new attempt.
        controller.enable("a");
        backend.events.online(again);
        backend.events.failed(again);
        state("a", TunnelPolicy.State.CONNECTING);
        controller.disable("a");
        check(controller.disable("b"));
        check(backend.devices.isEmpty());
    }

    private void blocks() {
        TunnelPolicy.Attempt a = up("a");
        TunnelPolicy.Attempt b = up("b");
        backend.calls.clear();
        check(controller.block("a") && controller.block("a"));
        calls("stop a");
        backend.events.online(a);
        backend.events.failed(a);
        state("a", TunnelPolicy.State.BLOCKED);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        check(route("10.73.2.1").attempt == b);
        refused(() -> controller.retry("a"));
        rejected(IllegalArgumentException.class, () -> controller.enable("a"));
        refused(() -> controller.remove("a"));
        calls();
        controller.disable("a");
        calls("capture [b]");
        check(!controller.block("a"));
        controller.remove("a");
        check(controller.ids().equals(Arrays.asList("b")));
        rejected(IllegalArgumentException.class, () -> controller.status("a"));
    }

    private void restartsWithoutRecapture() throws ProfileException {
        refused(() -> controller.restart("a"));
        TunnelPolicy.Attempt a = up("a");
        TunnelPolicy.Attempt b = up("b");
        backend.events.traffic(a, 15, 20);
        backend.calls.clear();
        TunnelPolicy.Capture captured = backend.capture;
        backend.duringStop =
                () -> {
                    action("10.73.1.1", TunnelPolicy.Action.DROP);
                    check(route("10.73.2.1").attempt == b);
                    check(!controller.accepts(a, NumericIp.parse("fd73:1::1")));
                };
        check(controller.block("a"));
        calls("stop a");
        for (String route :
                Arrays.asList("10.73.1.0/24", "FD73:1:0::/64", "10.73.1.1/32", "fd73:1::1/128")) {
            String text =
                    Fixtures.peerFile(new Fixtures.Keys(), serverA, 3, 1003)
                            .replace("10.73.3.0/24, fd73:3::/64", route);
            controller.add(TunnelProfile.parse("other", text));
            rejected(IllegalArgumentException.class, () -> controller.enable("other"));
            controller.remove("other");
        }
        calls();

        // A capture call here would release or rebuild the reservation needlessly.
        backend.broken = "capture";
        backend.duringStart =
                () -> {
                    action("10.73.1.1", TunnelPolicy.Action.DROP);
                    action("fd73:1::1", TunnelPolicy.Action.DROP);
                    check(route("10.73.2.1").attempt == b);
                    backend.events.online(a);
                    backend.events.failed(a);
                    state("a", TunnelPolicy.State.CONNECTING);
                };
        controller.restart("a");
        TunnelPolicy.Attempt connecting = backend.last;
        check(connecting != a && backend.devices.size() == 2);
        calls("start a");
        controller.restart("a");
        calls("stop a", "start a");
        TunnelPolicy.Attempt resumed = backend.last;
        check(resumed != connecting && !backend.devices.containsKey(connecting));
        backend.events.online(connecting);
        state("a", TunnelPolicy.State.CONNECTING);
        backend.events.online(resumed);
        backend.events.traffic(a, 100, 200);
        backend.events.failed(a);
        backend.events.traffic(resumed, 3, 4);
        check(controller.status("a").txBytes == 18 && controller.status("a").rxBytes == 24);
        check(route("10.73.1.1").attempt == resumed && route("10.73.2.1").attempt == b);
        check(!controller.accepts(a, NumericIp.parse("fd73:1::1")));
        check(controller.accepts(resumed, NumericIp.parse("fd73:1::1")));
        controller.restart("a");
        calls("stop a", "start a");
        check(backend.last != resumed && !backend.devices.containsKey(resumed));
        state("a", TunnelPolicy.State.CONNECTING);
        check(controller.block("a"));
        calls("stop a");
        check(captured == backend.capture);
    }

    private void restartAfterStopError() {
        TunnelPolicy.Attempt original = up("a");
        backend.calls.clear();
        backend.broken = "stop";
        refused(() -> controller.restart("a"));
        refused(() -> controller.restart("a"));
        calls("stop a", "stop a");
        check(backend.devices.containsKey(original));
        state("a", TunnelPolicy.State.BLOCKED);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        backend.broken = "start";
        controller.restart("a");
        calls("stop a", "start a");
        check(backend.devices.isEmpty());
        state("a", TunnelPolicy.State.FAILED);
        refused(() -> controller.restart("a"));
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        backend.broken = null;
        controller.retry("a");
        calls("start a");
        backend.events.online(backend.last);
        state("a", TunnelPolicy.State.UP);
    }

    private void oneTunnelPerConfig() throws ProfileException {
        String second =
                "[Peer]\nPublicKey = "
                        + serverB.shared
                        + "\nAllowedIPs = 10.80.0.0/16\nEndpoint = 192.0.2.1:9\n";
        controller.remove("a");
        controller.add(
                TunnelProfile.parse("a", Fixtures.peerFile(clientA, serverA, 1, 1001) + second));
        TunnelPolicy.Attempt a = up("a");
        calls("capture [a]", "start a");
        check(backend.devices.size() == 1 && backend.devices.get(a).peers.size() == 2);
        check(route("10.73.1.1").attempt == a && route("10.80.0.1").attempt == a);
        // Both peers share one lifecycle.
        backend.fail(a);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        action("10.80.0.1", TunnelPolicy.Action.DROP);
    }

    private void splitWithDefault() throws ProfileException {
        Fixtures.Keys client = new Fixtures.Keys();
        String all =
                Fixtures.peerFile(client, serverA, 3, 1003)
                        .replace("10.73.3.0/24, fd73:3::/64", "0.0.0.0/0, ::/0")
                        .replace("MTU = 1280", "DNS = 9.9.9.9");
        controller.add(TunnelProfile.parse("all", all));
        TunnelPolicy.Attempt a = up("a");
        TunnelPolicy.Attempt wide = up("all");
        check(route("10.73.1.1").attempt == a && route("9.9.9.9").attempt == wide);
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.TUNNEL);
        check(backend.capture.dnsOwner.id.equals("all"));
        check(controller.accepts(a, NumericIp.parse("10.73.1.1")));
        check(!controller.accepts(wide, NumericIp.parse("10.73.1.1")));
        // A failed split tunnel must not fall back to the default tunnel.
        backend.fail(a);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        action("fd73:1::1", TunnelPolicy.Action.DROP);
        check(!controller.accepts(a, NumericIp.parse("10.73.1.1")));
        check(!controller.accepts(wide, NumericIp.parse("10.73.1.1")));
        backend.calls.clear();
        controller.add(TunnelProfile.parse("rival", all.replace(client.secret, serverB.secret)));
        rejected(IllegalArgumentException.class, () -> controller.enable("rival"));
        calls();
        state("rival", TunnelPolicy.State.STOPPED);
        check(route("9.9.9.9").attempt == wide);
    }

    private void enforcesCapturePlan() throws ProfileException {
        TunnelPolicy.Attempt a = up("a");
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.SYSTEM);
        String onlyV4 =
                Fixtures.peerFile(new Fixtures.Keys(), serverA, 3, 1003)
                        .replace("10.73.3.0/24, fd73:3::/64", "0.0.0.0/1, 128.0.0.0/1");
        controller.add(TunnelProfile.parse("all", onlyV4));
        up("all");
        TunnelPolicy.Capture plan = backend.capture;
        check(plan.dnsMode == TunnelPolicy.DnsMode.BLOCK && plan.dnsOwner == null);
        check(
                plan.prefixes.equals(
                        Arrays.asList(
                                new TunnelPolicy.Prefix("0.0.0.0/0"),
                                new TunnelPolicy.Prefix("::/0"))));
        action("2001:db8::1", TunnelPolicy.Action.DROP);
        check(route("fd73:1::1").attempt == a);
        backend.broken = "capture";
        refused(() -> controller.disable("all"));
        check(backend.capture == plan);
        action("2001:db8::1", TunnelPolicy.Action.DROP);
        backend.broken = null;
        check(controller.disable("all"));
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.SYSTEM);
        check(backend.capture.prefixes.equals(backend.devices.get(a).routing.prefixes));
        action("2001:db8::1", TunnelPolicy.Action.BYPASS);

        for (int i = 4; i <= 5; i++) {
            String dns =
                    Fixtures.peerFile(new Fixtures.Keys(), serverB, i, 1004)
                            .replace("MTU = 1280", "DNS = 10.73." + i + ".53");
            controller.add(TunnelProfile.parse("dns" + i, dns));
        }
        TunnelPolicy.Attempt owner = up("dns4");
        backend.calls.clear();
        rejected(IllegalArgumentException.class, () -> controller.enable("dns5"));
        backend.fail(owner);
        rejected(IllegalArgumentException.class, () -> controller.enable("dns5"));
        calls();
        action("10.73.4.53", TunnelPolicy.Action.DROP);
        check(backend.capture.dnsOwner.id.equals("dns4"));
        check(controller.disable("dns4"));
        up("dns5");
        check(backend.capture.dnsOwner.id.equals("dns5"));
    }

    private void rejectsConflicts() throws ProfileException {
        TunnelProfile sameKey =
                TunnelProfile.parse("c", Fixtures.peerFile(clientA, serverB, 3, 1003));
        IllegalArgumentException e =
                rejected(IllegalArgumentException.class, () -> controller.add(sameKey));
        check(!e.toString().contains(clientA.secret));
        TunnelProfile sameId =
                TunnelProfile.parse("a", Fixtures.peerFile(new Fixtures.Keys(), serverB, 3, 1003));
        rejected(IllegalArgumentException.class, () -> controller.add(sameId));
        rejected(IllegalArgumentException.class, () -> controller.enable("missing"));

        String port = "MTU = 1280\nListenPort = 5000";
        for (int i = 4; i < 6; i++) {
            String text = Fixtures.peerFile(new Fixtures.Keys(), serverA, i, 1003);
            controller.add(TunnelProfile.parse("port" + i, text.replace("MTU = 1280", port)));
        }
        up("port4");
        backend.calls.clear();
        rejected(IllegalArgumentException.class, () -> controller.enable("port5"));
        calls();
        controller.disable("port4");
        up("port5");
    }

    private void survivesBackendErrors() {
        TunnelPolicy.Attempt b = up("b");
        backend.broken = "capture";
        refused(() -> controller.enable("a"));
        state("a", TunnelPolicy.State.STOPPED);
        check(route("10.73.2.1").attempt == b && backend.devices.size() == 1);

        backend.broken = "start";
        controller.enable("a");
        state("a", TunnelPolicy.State.FAILED);
        action("10.73.1.1", TunnelPolicy.Action.DROP);

        // Reports may arrive before start returns.
        backend.broken = null;
        backend.duringStart = () -> backend.fail(backend.last);
        controller.retry("a");
        state("a", TunnelPolicy.State.FAILED);
        backend.duringStart = () -> backend.events.online(backend.last);
        controller.retry("a");
        state("a", TunnelPolicy.State.UP);

        backend.calls.clear();
        backend.broken = "stop";
        refused(() -> controller.disable("a"));
        calls("stop a");
        state("a", TunnelPolicy.State.BLOCKED);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        backend.broken = "capture";
        refused(() -> controller.disable("a"));
        calls("stop a", "capture [b]");
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        backend.broken = null;
        check(controller.disable("a"));
        calls("capture [b]");
        action("10.73.1.1", TunnelPolicy.Action.BYPASS);
        check(route("10.73.2.1").attempt == b);
    }

    private void revokes() {
        TunnelPolicy.Attempt a = up("a");
        up("b");
        backend.calls.clear();
        backend.broken = "stop";
        check(!controller.revoke());
        calls("stop a", "stop b");
        refused(() -> controller.remove("a"));
        backend.broken = null;
        check(controller.revoke() && backend.devices.isEmpty());
        calls("stop a", "stop b");
        backend.events.online(a);
        action("10.73.1.1", TunnelPolicy.Action.DROP);
        refused(() -> controller.enable("a"));
        check(controller.revoke() && !controller.disable("a"));
        calls();
        controller.remove("a");
    }

    public static void main(String[] args) throws ProfileException {
        new TunnelControllerTest().runsBothIndependently();
        new TunnelControllerTest().blocks();
        new TunnelControllerTest().restartsWithoutRecapture();
        new TunnelControllerTest().restartAfterStopError();
        new TunnelControllerTest().oneTunnelPerConfig();
        new TunnelControllerTest().splitWithDefault();
        new TunnelControllerTest().enforcesCapturePlan();
        new TunnelControllerTest().rejectsConflicts();
        new TunnelControllerTest().survivesBackendErrors();
        new TunnelControllerTest().revokes();
        System.out.println("TunnelControllerTest passed");
    }
}
