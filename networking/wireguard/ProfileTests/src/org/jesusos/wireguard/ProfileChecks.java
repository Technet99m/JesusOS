package org.jesusos.wireguard;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Import, conflict and lifecycle checks that use only APIs shared by the JVM and ART.
 *
 * <p>Keys are generated per run and stay in memory. Failures carry no message, so a caller can
 * report {@link #line} without disclosing input.
 */
final class ProfileChecks {
    enum Case {
        imports,
        identity,
        collisions,
        defaults,
        resolver,
        reserve,
        toggle
    }

    private static final String CANARY = "profile-canary";
    private static final TunnelPolicy.State UP = TunnelPolicy.State.UP;
    private static final TunnelPolicy.State FAILED = TunnelPolicy.State.FAILED;
    private static final TunnelPolicy.State CONNECTING = TunnelPolicy.State.CONNECTING;
    private static final TunnelPolicy.State BLOCKED = TunnelPolicy.State.BLOCKED;
    private static final TunnelPolicy.State STOPPED = TunnelPolicy.State.STOPPED;

    /** Text that must never leave the process. Covers keys and recognizable parts of the files. */
    private final List<String> sensitive =
            new ArrayList<>(
                    Arrays.asList(CANARY, "PrivateKey =", "PublicKey =", "AllowedIPs =", "10.73."));

    private FakeBackend backend;
    private TunnelController controller;

    /** One X25519 pair from the platform provider. */
    final class Keys {
        final byte[] secret;
        final String secretText;
        final String publicText;

        Keys() throws GeneralSecurityException {
            KeyPair pair = KeyPairGenerator.getInstance("XDH").generateKeyPair();
            // Conscrypt does not implement XECPrivateKey, so take the raw key from the RFC 8410
            // encodings, where it is the last 32 bytes.
            secret = tail(pair.getPrivate().getEncoded(), 48);
            secretText = track(secret);
            publicText = track(tail(pair.getPublic().getEncoded(), 44));
        }
    }

    private static byte[] tail(byte[] encoded, int length) {
        check(encoded.length == length);
        return Arrays.copyOfRange(encoded, length - 32, length);
    }

    private String track(byte[] key) {
        String text = Base64.getEncoder().encodeToString(key);
        sensitive.add(text);
        StringBuilder hex = new StringBuilder();
        for (byte b : key) {
            hex.append(Character.forDigit((b >> 4) & 15, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        sensitive.add(hex.toString());
        return text;
    }

    void run(Case test) throws Exception {
        backend = new FakeBackend();
        backend.secret = CANARY;
        controller = new TunnelController(backend);
        switch (test) {
            case imports:
                imports();
                break;
            case identity:
                identity();
                break;
            case collisions:
                collisions();
                break;
            case defaults:
                defaults();
                break;
            case resolver:
                resolver();
                break;
            case reserve:
                reserve();
                break;
            case toggle:
                toggle();
                break;
        }
    }

    static String names() {
        List<String> names = new ArrayList<>();
        for (Case test : Case.values()) names.add(test.name());
        return String.join(",", names);
    }

    boolean discloses(String text) {
        for (String value : sensitive) if (text.contains(value)) return true;
        return false;
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    /** Line in the failing case's own method, or 0. Skips shared helpers. */
    static int line(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (!frame.getClassName().equals(ProfileChecks.class.getName())) continue;
            for (Case test : Case.values()) {
                if (frame.getMethodName().equals(test.name())) return frame.getLineNumber();
            }
        }
        return 0;
    }

    interface Action {
        void run() throws Exception;
    }

    /** Require this failure type, with nothing sensitive in its message, trace or causes. */
    <T extends Exception> T rejected(Class<T> type, Action action) {
        Exception failure = null;
        try {
            action.run();
        } catch (Exception e) {
            failure = e;
        }
        check(type.isInstance(failure));
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace, true));
        check(!discloses(trace.toString()) && failure.getCause() == null);
        return type.cast(failure);
    }

    static String file(String secret, String peer, String extra, String routes) {
        return "# "
                + CANARY
                + "\n[Interface]\nPrivateKey = "
                + secret
                + "\nAddress = 10.73.200.2/32, fd73:200::2/128\n"
                + extra
                + "\n[Peer]\nPublicKey = "
                + peer
                + "\nAllowedIPs = "
                + routes
                + "\nEndpoint = 192.0.2.1:51820\nPersistentKeepalive = 5\n";
    }

    static String split(int network) {
        return "10.73." + network + ".0/24, fd73:" + network + "::/64";
    }

    /** Import with fresh keys and save the profile, disabled. */
    private void add(String id, String extra, String routes) throws Exception {
        controller.add(
                TunnelProfile.parse(
                        id, file(new Keys().secretText, new Keys().publicText, extra, routes)));
        state(id, STOPPED);
    }

    private TunnelPolicy.Attempt up(String id) {
        controller.enable(id);
        state(id, CONNECTING);
        TunnelPolicy.Attempt attempt = backend.last;
        backend.events.online(attempt);
        state(id, UP);
        return attempt;
    }

    private void state(String id, TunnelPolicy.State expected) {
        check(controller.status(id).state == expected);
    }

    private void forwards(TunnelPolicy.Attempt attempt, String... addresses) {
        for (String address : addresses) {
            TunnelPolicy.Decision decision = controller.route(NumericIp.parse(address));
            check(decision.action == TunnelPolicy.Action.FORWARD && decision.attempt == attempt);
        }
    }

    private void action(TunnelPolicy.Action expected, String... addresses) {
        for (String address : addresses) {
            check(controller.route(NumericIp.parse(address)).action == expected);
        }
    }

    private void drops(String... addresses) {
        action(TunnelPolicy.Action.DROP, addresses);
    }

    private void bypasses(String... addresses) {
        action(TunnelPolicy.Action.BYPASS, addresses);
    }

    /** Enabling must fail before the backend sees anything. */
    private void conflicts(String id) {
        int calls = backend.calls.size();
        rejected(IllegalArgumentException.class, () -> controller.enable(id));
        check(backend.calls.size() == calls);
        state(id, STOPPED);
    }

    private void imports() throws Exception {
        Keys client = new Keys();
        Keys server = new Keys();
        String text = file(client.secretText, server.publicText, "MTU = 1280", split(1));
        TunnelProfile profile = TunnelProfile.parse("a", text);
        check(Arrays.equals(profile.privateKey.copyBytes(), client.secret));
        // The derived identity must equal the public key the provider generated.
        check(profile.privateKey.matches(WireGuardKey.decode(client.publicText)));
        check(!profile.privateKey.matches(WireGuardKey.decode(server.publicText)));
        check(profile.mtu == 1280 && profile.addresses.size() == 2 && profile.peers.size() == 1);
        check(profile.routing.prefixes.size() == 2);
        TunnelProfile.Peer peer = profile.peers.get(0);
        check(peer.publicKey.matches(WireGuardKey.decode(server.publicText)));
        check(peer.endpointPort == 51820 && peer.persistentKeepalive == 5);
        check(!discloses(profile + " " + profile.privateKey + " " + peer + " " + peer.publicKey));

        importError(3, text.replace(client.secretText, client.secretText.substring(1)));
        importError(5, text.replace("MTU = 1280", "PostUp = " + CANARY));
        importError(5, text.replace("MTU = 1280", CANARY));
        importError(9, text.replace("192.0.2.1", CANARY + ".invalid"));
    }

    private void importError(int line, String text) {
        ProfileException failure =
                rejected(ProfileException.class, () -> TunnelProfile.parse("bad", text));
        check(failure.line == line);
    }

    private void identity() throws Exception {
        Keys client = new Keys();
        String peer = new Keys().publicText;
        controller.add(TunnelProfile.parse("a", file(client.secretText, peer, "", split(1))));

        // X25519 ignores the low three bits, so this is different text for the same identity.
        byte[] alias = client.secret.clone();
        alias[0] ^= 1;
        String aliasText = track(alias);
        check(!aliasText.equals(client.secretText));
        for (String secret : new String[] {client.secretText, aliasText}) {
            TunnelProfile same = TunnelProfile.parse("b", file(secret, peer, "", split(2)));
            check(same.privateKey.matches(WireGuardKey.decode(client.publicText)));
            rejected(IllegalArgumentException.class, () -> controller.add(same));
        }
        // Bit 3 does count.
        byte[] other = client.secret.clone();
        other[0] ^= 8;
        controller.add(TunnelProfile.parse("b", file(track(other), peer, "", split(2))));
        check(controller.ids().equals(Arrays.asList("a", "b")));
        check(backend.calls.isEmpty());
    }

    private void collisions() throws Exception {
        add("a", "ListenPort = 5000", split(1));
        rejected(IllegalArgumentException.class, () -> add("a", "", split(2)));
        add("route", "", "10.73.9.0/24, fd73:1:0::/64");
        add("port", "ListenPort = 5000", split(3));
        TunnelPolicy.Attempt a = up("a");
        conflicts("route");
        conflicts("port");
        forwards(a, "10.73.1.1", "fd73:1::1");
        bypasses("10.73.9.1", "10.73.3.1");
        // Both become usable once the owner releases its claim.
        check(controller.disable("a"));
        up("route");
        up("port");
        conflicts("a");
    }

    private void defaults() throws Exception {
        add("a", "", split(1));
        add("all", "", "0.0.0.0/0, ::/0");
        add("rival", "", "0.0.0.0/1, 128.0.0.0/1");
        TunnelPolicy.Attempt a = up("a");
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.SYSTEM);
        bypasses("192.0.2.9", "2001:db8::9");
        TunnelPolicy.Attempt all = up("all");
        check(backend.devices.size() == 2);
        // No resolver was configured, so system DNS must not leak around the default.
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.BLOCK);
        forwards(a, "10.73.1.1", "fd73:1::1");
        forwards(all, "192.0.2.9", "2001:db8::9");
        check(controller.accepts(a, NumericIp.parse("10.73.1.1")));
        check(!controller.accepts(all, NumericIp.parse("10.73.1.1")));
        conflicts("rival");

        check(controller.disable("all"));
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.SYSTEM);
        forwards(a, "10.73.1.1");
        bypasses("192.0.2.9", "2001:db8::9");
        // A default in one family still captures the other.
        TunnelPolicy.Attempt rival = up("rival");
        forwards(rival, "192.0.2.9");
        drops("2001:db8::9");
    }

    private void resolver() throws Exception {
        add("dns1", "DNS = 10.73.1.53", split(1));
        add("dns2", "DNS = 10.73.2.53", split(2));
        add("steal", "", "10.73.1.53/32");
        TunnelPolicy.Attempt owner = up("dns1");
        check(backend.capture.dnsMode == TunnelPolicy.DnsMode.TUNNEL);
        check(backend.capture.dnsOwner.id.equals("dns1"));
        forwards(owner, "10.73.1.53");
        conflicts("dns2");
        conflicts("steal");
        // A failed owner keeps DNS. Lookups drop instead of moving elsewhere.
        backend.fail(owner);
        conflicts("dns2");
        drops("10.73.1.53");
        check(backend.capture.dnsOwner.id.equals("dns1"));
        check(controller.disable("dns1"));
        up("dns2");
        check(backend.capture.dnsOwner.id.equals("dns2"));
    }

    private void reserve() throws Exception {
        String[] routes = {"10.73.1.1", "fd73:1::1"};
        add("a", "", split(1));
        add("all", "", "0.0.0.0/0, ::/0");
        add("narrow", "", "10.73.1.1/32");
        TunnelPolicy.Attempt first = up("a");
        TunnelPolicy.Attempt all = up("all");
        TunnelPolicy.Capture captured = backend.capture;

        backend.fail(first);
        state("a", FAILED);
        drops(routes);
        check(!controller.accepts(all, NumericIp.parse(routes[0])));
        conflicts("narrow");

        controller.retry("a");
        TunnelPolicy.Attempt second = backend.last;
        check(second != first);
        // A late report from the failed device cannot revive the tunnel.
        backend.events.online(first);
        state("a", CONNECTING);
        drops(routes);
        conflicts("narrow");
        backend.events.online(second);
        forwards(second, routes);

        backend.duringStop = () -> drops(routes);
        backend.duringStart = () -> drops(routes);
        controller.restart("a");
        TunnelPolicy.Attempt third = backend.last;
        check(third != second && !backend.devices.containsKey(second));
        state("a", CONNECTING);
        drops(routes);
        conflicts("narrow");
        backend.events.online(third);
        forwards(third, routes);

        // Backend errors that echo a secret fail closed too.
        backend.broken = "stop";
        rejected(IllegalStateException.class, () -> controller.restart("a"));
        state("a", BLOCKED);
        drops(routes);
        backend.broken = "start";
        controller.restart("a");
        state("a", FAILED);
        drops(routes);
        backend.broken = null;
        forwards(all, "192.0.2.9");
        check(backend.capture == captured);

        // Only an explicit disable releases the routes to the default tunnel.
        check(controller.disable("a"));
        forwards(all, routes);
    }

    private void toggle() throws Exception {
        add("a", "", split(1));
        add("b", "", split(2));
        TunnelPolicy.Attempt a = up("a");
        TunnelPolicy.Attempt b = up("b");
        check(backend.devices.size() == 2);
        check(!backend.devices.get(a).privateKey.matches(backend.devices.get(b).privateKey));
        backend.events.traffic(a, 3, 4);
        backend.events.traffic(b, 50, 60);
        check(controller.status("a").txBytes == 3 && controller.status("b").rxBytes == 60);

        check(controller.disable("a"));
        state("a", STOPPED);
        state("b", UP);
        bypasses("10.73.1.1", "fd73:1::1");
        forwards(b, "10.73.2.1", "fd73:2::1");
        TunnelPolicy.Attempt again = up("a");
        check(again != a);
        forwards(again, "10.73.1.1");
        forwards(b, "10.73.2.1");
        check(controller.status("b").txBytes == 50);

        check(controller.disable("b"));
        state("a", UP);
        state("b", STOPPED);
        forwards(again, "10.73.1.1", "fd73:1::1");
        bypasses("10.73.2.1");
        rejected(IllegalStateException.class, () -> controller.remove("a"));
        check(controller.disable("a") && !controller.disable("a"));
        check(backend.devices.isEmpty() && backend.capture.reserved.isEmpty());
        // Toggling one tunnel never stopped or restarted the other.
        check(
                backend.calls.equals(
                        Arrays.asList(
                                "capture [a]",
                                "start a",
                                "capture [a, b]",
                                "start b",
                                "stop a",
                                "capture [b]",
                                "capture [b, a]",
                                "start a",
                                "stop b",
                                "capture [a]",
                                "stop a",
                                "capture []")));
    }

    /** Host JVM run, used by build.sh before packaging. */
    public static void main(String[] args) throws Exception {
        ProfileChecks checks = new ProfileChecks();
        for (Case test : Case.values()) {
            try {
                checks.run(test);
            } catch (Exception | AssertionError failure) {
                System.err.println("Failed " + test.name() + " at line " + line(failure));
                System.exit(1);
            }
        }
        System.out.println("ProfileChecks passed on the host JVM");
    }
}
