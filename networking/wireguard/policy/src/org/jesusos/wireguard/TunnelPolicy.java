package org.jesusos.wireguard;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Routing and lifecycle decisions for one authorized Android profile. Performs no I/O. */
public final class TunnelPolicy {
    public enum Action {
        FORWARD,
        DROP,
        BYPASS
    }

    public enum State {
        CONNECTING,
        UP,
        FAILED,
        BLOCKED,
        STOPPED
    }

    public enum DnsMode {
        SYSTEM,
        TUNNEL,
        BLOCK
    }

    public static final class Prefix {
        public final InetAddress network;
        public final int length;
        private final byte[] bytes;

        Prefix(String cidr) {
            if (cidr == null || !cidr.contains("/"))
                throw new IllegalArgumentException("Expected CIDR");
            int slash = cidr.indexOf('/');
            network = NumericIp.parse(cidr.substring(0, slash));
            bytes = network.getAddress();
            length = NumericIp.decimal(cidr.substring(slash + 1), bytes.length * 8);
            for (int bit = length; bit < bytes.length * 8; bit++) {
                if ((bytes[bit / 8] & (0x80 >>> (bit % 8))) != 0) {
                    throw new IllegalArgumentException("Allowed IP has nonzero host bits");
                }
            }
        }

        boolean contains(byte[] address) {
            if (address.length != bytes.length) return false;
            int whole = length / 8;
            for (int i = 0; i < whole; i++) if (address[i] != bytes[i]) return false;
            int rest = length % 8;
            return rest == 0 || ((address[whole] ^ bytes[whole]) & (255 << (8 - rest))) == 0;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Prefix)) return false;
            Prefix that = (Prefix) other;
            return length == that.length && network.equals(that.network);
        }

        @Override
        public int hashCode() {
            return network.hashCode() * 31 + length;
        }
    }

    /** Non-secret routing inputs. Configs contain neither endpoints nor key material. */
    public static final class Config {
        public final String id;
        public final List<String> allowedIps;
        public final List<String> dnsServers;
        public final List<Prefix> prefixes;
        public final List<InetAddress> resolvers;
        private final boolean claimsDefault;

        static void validateId(String id) {
            if (id == null || !id.matches("[A-Za-z0-9_.-]{1,64}")) {
                throw new IllegalArgumentException("Invalid tunnel ID");
            }
        }

        public Config(String id, List<String> allowedIps, List<String> dnsServers) {
            validateId(id);
            this.id = id;
            this.allowedIps = Collections.unmodifiableList(new ArrayList<>(allowedIps));
            this.dnsServers = Collections.unmodifiableList(new ArrayList<>(dnsServers));
            List<Prefix> routes = new ArrayList<>();
            for (String text : this.allowedIps) routes.add(new Prefix(text));
            if (routes.isEmpty() || new HashSet<>(routes).size() != routes.size()) {
                throw new IllegalArgumentException("Expected distinct allowed IPs");
            }
            prefixes = Collections.unmodifiableList(routes);
            claimsDefault = coversFamily(prefixes, 32) || coversFamily(prefixes, 128);
            List<InetAddress> servers = new ArrayList<>();
            for (String text : this.dnsServers) {
                InetAddress dns = NumericIp.parse(text);
                if (!validResolver(dns) || servers.contains(dns) || match(dns.getAddress()) < 0) {
                    throw new IllegalArgumentException(
                            "Expected distinct DNS servers inside allowed IPs");
                }
                servers.add(dns);
            }
            resolvers = Collections.unmodifiableList(servers);
        }

        static boolean validResolver(InetAddress dns) {
            return !dns.isAnyLocalAddress()
                    && !dns.isLoopbackAddress()
                    && !dns.isLinkLocalAddress()
                    && !dns.isMulticastAddress()
                    && !NumericIp.isMapped(dns)
                    && !Arrays.equals(dns.getAddress(), new byte[] {-1, -1, -1, -1});
        }

        // Two /1s (and other subdivisions) can claim a default just like a /0. Aligned
        // CIDRs are disjoint or nested, so jump across the widest range at each boundary.
        private static boolean coversFamily(List<Prefix> prefixes, int width) {
            Map<BigInteger, Integer> lengths = new HashMap<>();
            for (Prefix prefix : prefixes) {
                if (prefix.bytes.length * 8 != width) continue;
                if (prefix.length == 0) return true;
                BigInteger base = new BigInteger(1, prefix.bytes);
                lengths.put(base, Math.min(prefix.length, lengths.getOrDefault(base, width)));
            }
            BigInteger next = BigInteger.ZERO;
            while (lengths.containsKey(next)) {
                next = next.add(BigInteger.ONE.shiftLeft(width - lengths.get(next)));
            }
            return next.testBit(width);
        }

        private int match(byte[] address) {
            int best = -1;
            for (Prefix prefix : prefixes) {
                if (prefix.length > best && prefix.contains(address)) best = prefix.length;
            }
            return best;
        }
    }

    /** A backend callback must present this specific device attempt, never just the ID. */
    public static final class Attempt {
        public final String id;

        private Attempt(String id) {
            this.id = id;
        }
    }

    private static final class Tunnel {
        final Config config;
        Attempt attempt;
        State state = State.CONNECTING;
        // Preserve an outage or stop reservation through retries until a fresh online event.
        boolean protectedUntilOnline;
        long txBytes;
        long rxBytes;

        Tunnel(Config config) {
            this.config = config;
            attempt = new Attempt(config.id);
        }
    }

    /** Complete profile capture, including unreachable addresses that must not bypass the VPN. */
    public static final class Capture {
        private static final List<Prefix> ALL =
                Collections.unmodifiableList(
                        Arrays.asList(new Prefix("0.0.0.0/0"), new Prefix("::/0")));
        public final List<Config> reserved;
        public final List<Prefix> prefixes;
        public final DnsMode dnsMode;
        /** Present only for TUNNEL. Use this configuration's resolvers exclusively. */
        public final Config dnsOwner;

        private final boolean full;

        private Capture(Iterable<Tunnel> tunnels) {
            List<Config> configs = new ArrayList<>();
            List<Prefix> routes = new ArrayList<>();
            Config dns = null;
            boolean hasDefault = false;
            for (Tunnel tunnel : tunnels) {
                Config config = tunnel.config;
                if (config.claimsDefault) {
                    if (hasDefault) throw new IllegalArgumentException("Competing default tunnels");
                    hasDefault = true;
                }
                if (!config.resolvers.isEmpty()) {
                    if (dns != null) throw new IllegalArgumentException("Competing DNS owners");
                    dns = config;
                }
                configs.add(config);
                routes.addAll(config.prefixes);
            }
            // Several disjoint split tunnels can also cover a whole family together.
            full =
                    hasDefault
                            || (configs.size() > 1
                                    && (Config.coversFamily(routes, 32)
                                            || Config.coversFamily(routes, 128)));
            reserved = Collections.unmodifiableList(configs);
            prefixes = full ? ALL : Collections.unmodifiableList(routes);
            dnsOwner = dns;
            dnsMode = dns != null ? DnsMode.TUNNEL : full ? DnsMode.BLOCK : DnsMode.SYSTEM;
        }
    }

    public static final class Decision {
        public final Action action;
        public final String id;
        public final Attempt attempt;

        private Decision(Action action, Tunnel owner) {
            this.action = action;
            id = owner == null ? null : owner.config.id;
            attempt = action == Action.FORWARD ? owner.attempt : null;
        }
    }

    public static final class Status {
        public final State state;
        public final long txBytes;
        public final long rxBytes;

        private Status(Tunnel tunnel) {
            state = tunnel == null ? State.STOPPED : tunnel.state;
            txBytes = tunnel == null ? 0 : tunnel.txBytes;
            rxBytes = tunnel == null ? 0 : tunnel.rxBytes;
        }
    }

    private final Map<String, Tunnel> tunnels = new LinkedHashMap<>();
    private Capture capture = new Capture(tunnels.values());
    private boolean revoked;

    /** Reserve routes immediately. Only a matching online callback permits traffic. */
    public synchronized Attempt start(Config config) {
        if (revoked) throw new IllegalStateException("Profile authorization revoked");
        if (tunnels.containsKey(config.id))
            throw new IllegalArgumentException("Tunnel ID already active");
        Tunnel next = new Tunnel(config);
        List<Tunnel> proposed = new ArrayList<>(tunnels.values());
        proposed.add(next);
        Capture plan = new Capture(proposed);
        Set<Prefix> seen = new HashSet<>();
        for (Tunnel tunnel : proposed) {
            for (Prefix prefix : tunnel.config.prefixes) {
                if (!seen.add(prefix)) throw new IllegalArgumentException("Conflicting allowed IP");
                if (tunnel.protectedUntilOnline) {
                    for (Prefix requested : config.prefixes) {
                        if (prefix.length < requested.length && prefix.contains(requested.bytes)) {
                            throw new IllegalArgumentException(
                                    "Route reserved by an unavailable tunnel");
                        }
                    }
                }
            }
            for (InetAddress dns : tunnel.config.resolvers) {
                if (owner(proposed, dns) != tunnel) {
                    throw new IllegalArgumentException(
                            "DNS server would route through another tunnel");
                }
            }
        }
        tunnels.put(config.id, next);
        capture = plan;
        return next.attempt;
    }

    private static Tunnel owner(Iterable<Tunnel> candidates, InetAddress address) {
        byte[] bytes = address.getAddress();
        Tunnel best = null;
        int length = -1;
        for (Tunnel tunnel : candidates) {
            int match = tunnel.config.match(bytes);
            if (match > length) {
                best = tunnel;
                length = match;
            }
        }
        return best;
    }

    public Decision route(String literal) {
        return route(NumericIp.parse(literal));
    }

    public synchronized Decision route(InetAddress address) {
        if (revoked) return new Decision(Action.DROP, null);
        Tunnel tunnel = owner(tunnels.values(), address);
        if (tunnel == null) return new Decision(capture.full ? Action.DROP : Action.BYPASS, null);
        return new Decision(tunnel.state == State.UP ? Action.FORWARD : Action.DROP, tunnel);
    }

    /** Apply the same longest-prefix rule to inbound plaintext before delivering it to apps. */
    public synchronized boolean accepts(Attempt attempt, InetAddress source) {
        return attempt != null && source != null && route(source).attempt == attempt;
    }

    public synchronized Capture capture() {
        return capture;
    }

    /** Preview a release without changing the current policy until the backend commits. */
    synchronized Capture captureWithout(String id) {
        List<Tunnel> remaining = new ArrayList<>(tunnels.values());
        remaining.remove(tunnels.get(id));
        return new Capture(remaining);
    }

    /** Configurations with reservations. Use capture() for the effective ingress routes. */
    public synchronized List<Config> active() {
        return capture.reserved;
    }

    public synchronized Status status(String id) {
        return new Status(tunnels.get(id));
    }

    private Tunnel current(Attempt attempt) {
        Tunnel tunnel = tunnels.get(attempt.id);
        return tunnel != null && tunnel.attempt == attempt ? tunnel : null;
    }

    public synchronized boolean online(Attempt attempt) {
        Tunnel tunnel = current(attempt);
        if (tunnel == null || tunnel.state != State.CONNECTING) return false;
        tunnel.state = State.UP;
        tunnel.protectedUntilOnline = false;
        return true;
    }

    public synchronized boolean fail(Attempt attempt) {
        Tunnel tunnel = current(attempt);
        if (tunnel == null || (tunnel.state != State.UP && tunnel.state != State.CONNECTING))
            return false;
        tunnel.state = State.FAILED;
        tunnel.protectedUntilOnline = true;
        return true;
    }

    public synchronized Attempt retry(String id) {
        return reconnect(id, true);
    }

    /** Replace a live, connecting or blocked attempt without releasing any reservation. */
    public synchronized Attempt restart(String id) {
        return reconnect(id, false);
    }

    private Attempt reconnect(String id, boolean retry) {
        Tunnel tunnel = tunnels.get(id);
        if (tunnel == null || (tunnel.state == State.FAILED) != retry) {
            throw new IllegalStateException("Unexpected tunnel state for reconnect");
        }
        tunnel.protectedUntilOnline = true;
        tunnel.state = State.CONNECTING;
        tunnel.attempt = new Attempt(id);
        return tunnel.attempt;
    }

    /**
     * Stop forwarding without allowing fallback. Only an explicit stop releases this reservation.
     */
    public synchronized boolean block(String id) {
        Tunnel tunnel = tunnels.get(id);
        if (tunnel == null || tunnel.state == State.BLOCKED) return false;
        tunnel.state = State.BLOCKED;
        tunnel.protectedUntilOnline = true;
        return true;
    }

    public synchronized boolean stop(String id) {
        if (tunnels.remove(id) == null) return false;
        capture = new Capture(tunnels.values());
        return true;
    }

    /** Terminal for this profile session. Reauthorization requires a fresh policy. */
    public synchronized void revoke() {
        revoked = true;
        tunnels.clear();
        capture = new Capture(tunnels.values());
    }

    /** Record successful byte deltas. Ignore late events from an earlier generation. */
    public synchronized boolean record(Attempt attempt, long tx, long rx) {
        Tunnel tunnel = current(attempt);
        if (tunnel == null || tunnel.state != State.UP) return false;
        if (tx < 0 || rx < 0) throw new IllegalArgumentException("Negative byte count");
        long nextTx = Math.addExact(tunnel.txBytes, tx);
        tunnel.rxBytes = Math.addExact(tunnel.rxBytes, rx);
        tunnel.txBytes = nextTx;
        return true;
    }
}
