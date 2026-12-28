package org.jesusos.wireguard;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.security.ProviderException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One imported wg-quick file: one interface, one private key and one or more peers.
 *
 * <p>A profile always maps to exactly one tunnel, however many peers it has.
 */
public final class TunnelProfile {
    private static final int MAX_CHARS = 64 * 1024;
    // Bound work before parsing addresses or calculating cross-peer routing conflicts.
    private static final int MAX_PEERS = 32;
    private static final int MAX_ADDRESSES = 32;
    private static final int MAX_DNS = 8;
    private static final int MAX_ROUTES = 256;
    private static final Set<String> INTERFACE_SETTINGS =
            new HashSet<>(Arrays.asList("privatekey", "address", "dns", "mtu", "listenport"));
    private static final Set<String> PEER_SETTINGS =
            new HashSet<>(
                    Arrays.asList(
                            "publickey",
                            "presharedkey",
                            "allowedips",
                            "endpoint",
                            "persistentkeepalive"));
    private static final Set<String> HOOKS =
            new HashSet<>(Arrays.asList("preup", "postup", "predown", "postdown"));
    private static final Set<String> LISTS =
            new HashSet<>(Arrays.asList("address", "dns", "allowedips"));

    /** An interface address. Unlike an allowed IP, it may have host bits set. */
    public static final class Address {
        public final InetAddress address;
        public final int prefixLength;

        private Address(InetAddress address, int prefixLength) {
            this.address = address;
            this.prefixLength = prefixLength;
        }
    }

    public static final class Peer {
        public final WireGuardKey publicKey;
        /** Null when the peer has no preshared key. */
        public final WireGuardKey presharedKey;

        public final InetAddress endpointAddress;
        public final int endpointPort;
        public final List<TunnelPolicy.Prefix> allowedIps;
        /** Seconds, or 0 when disabled. */
        public final int persistentKeepalive;

        private Peer(
                WireGuardKey publicKey,
                WireGuardKey presharedKey,
                InetAddress endpointAddress,
                int endpointPort,
                List<TunnelPolicy.Prefix> allowedIps,
                int persistentKeepalive) {
            this.publicKey = publicKey;
            this.presharedKey = presharedKey;
            this.endpointAddress = endpointAddress;
            this.endpointPort = endpointPort;
            this.allowedIps = Collections.unmodifiableList(allowedIps);
            this.persistentKeepalive = persistentKeepalive;
        }
    }

    public final String id;
    public final WireGuardKey privateKey;
    public final List<Address> addresses;
    /** 0 when the file leaves the MTU to the backend. */
    public final int mtu;
    /** 0 when the backend should pick a free port. */
    public final int listenPort;

    public final List<Peer> peers;
    /** Non-secret routing view covering every peer's allowed IPs, for {@link TunnelPolicy}. */
    public final TunnelPolicy.Config routing;

    private TunnelProfile(
            String id,
            WireGuardKey privateKey,
            List<Address> addresses,
            int mtu,
            int listenPort,
            List<Peer> peers,
            TunnelPolicy.Config routing) {
        this.id = id;
        this.privateKey = privateKey;
        this.addresses = Collections.unmodifiableList(addresses);
        this.mtu = mtu;
        this.listenPort = listenPort;
        this.peers = Collections.unmodifiableList(peers);
        this.routing = routing;
    }

    private static final class Item {
        final String text;
        final int line;

        Item(String text, int line) {
            this.text = text;
            this.line = line;
        }
    }

    private static final class Section {
        final boolean isPeer;
        final int line;
        final Map<String, List<Item>> settings = new HashMap<>();

        Section(boolean isPeer, int line) {
            this.isPeer = isPeer;
            this.line = line;
        }

        List<Item> list(String name) {
            return settings.getOrDefault(name, Collections.emptyList());
        }

        Item optional(String name) {
            List<Item> items = list(name);
            return items.isEmpty() ? null : items.get(0);
        }

        Item required(String name, String missing) throws ProfileException {
            Item item = optional(name);
            if (item == null) throw new ProfileException(line, missing);
            return item;
        }
    }

    /**
     * Parse the supported subset of wg-quick. Never resolves names or runs anything.
     *
     * @throws IllegalArgumentException if the caller-supplied ID is invalid
     * @throws ProfileException if the file is malformed, ambiguous or uses anything unsupported
     */
    public static TunnelProfile parse(String id, String text) throws ProfileException {
        TunnelPolicy.Config.validateId(id);
        if (text.length() > MAX_CHARS) throw new ProfileException(0, "Configuration is too large");

        Section network = null;
        List<Section> peerSections = new ArrayList<>();
        for (Section section : sections(text)) {
            if (section.isPeer) {
                peerSections.add(section);
            } else if (network == null) {
                network = section;
            } else {
                throw new ProfileException(section.line, "Expected only one [Interface]");
            }
        }
        if (network == null) throw new ProfileException(0, "Missing [Interface]");
        if (peerSections.isEmpty()) throw new ProfileException(0, "Missing [Peer]");

        Item secret = network.required("privatekey", "Missing PrivateKey");
        WireGuardKey privateKey;
        try {
            privateKey = key(secret).asInterfaceKey();
        } catch (GeneralSecurityException | ProviderException failure) {
            throw new ProfileException(secret.line, "Cannot verify X25519 interface identity");
        }
        network.required("address", "Missing Address");
        List<Address> addresses = addresses(network.list("address"));
        int minimumMtu = 576;
        for (Address address : addresses) {
            if (address.address instanceof Inet6Address) minimumMtu = 1280;
        }
        int mtu = number(network.optional("mtu"), minimumMtu, 65535);
        int listenPort = number(network.optional("listenport"), 0, 65535);

        List<Peer> peers = new ArrayList<>();
        List<String> routes = new ArrayList<>();
        Set<TunnelPolicy.Prefix> seen = new HashSet<>();
        for (Section section : peerSections) {
            Peer peer = peer(section, routes, seen);
            for (Peer other : peers) {
                if (peer.publicKey.matches(other.publicKey)) {
                    throw new ProfileException(section.line, "Duplicate peer PublicKey");
                }
            }
            peers.add(peer);
        }
        TunnelPolicy.Config routing = routing(id, routes, seen, network.list("dns"));
        return new TunnelProfile(id, privateKey, addresses, mtu, listenPort, peers, routing);
    }

    private static List<Section> sections(String text) throws ProfileException {
        List<Section> sections = new ArrayList<>();
        Section current = null;
        int number = 0;
        int peers = 0;
        int routes = 0;
        for (String raw : text.split("\n", -1)) {
            number++;
            int comment = raw.indexOf('#');
            String line = comment < 0 ? raw : raw.substring(0, comment);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c != '\t' && (c < ' ' || c > '~')) {
                    throw new ProfileException(number, "Unexpected character");
                }
            }
            line = line.trim();
            if (line.isEmpty()) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.equals("[interface]") || lower.equals("[peer]")) {
                current = new Section(lower.equals("[peer]"), number);
                if (current.isPeer && ++peers > MAX_PEERS) {
                    throw new ProfileException(number, "Too many peers");
                }
                sections.add(current);
                continue;
            }
            int equals = line.indexOf('=');
            if (current == null || equals < 0) {
                throw new ProfileException(number, "Expected a section or setting");
            }
            String name = lower.substring(0, equals).trim();
            if (HOOKS.contains(name)) {
                throw new ProfileException(number, "Shell hooks are not supported");
            }
            if (!(current.isPeer ? PEER_SETTINGS : INTERFACE_SETTINGS).contains(name)) {
                throw new ProfileException(number, "Unsupported setting for this section");
            }
            boolean isList = LISTS.contains(name);
            if (!isList && current.settings.containsKey(name)) {
                throw new ProfileException(number, "Repeated setting");
            }
            List<Item> items = current.settings.computeIfAbsent(name, k -> new ArrayList<>());
            String value = line.substring(equals + 1);
            for (String part : isList ? value.split(",", MAX_ROUTES + 1) : new String[] {value}) {
                part = part.trim();
                if (part.isEmpty()) throw new ProfileException(number, "Empty value");
                if (name.equals("allowedips") && ++routes > MAX_ROUTES) {
                    throw new ProfileException(number, "Too many allowed IPs");
                }
                if (name.equals("dns") && items.size() >= MAX_DNS) {
                    throw new ProfileException(number, "Too many DNS servers");
                }
                if (name.equals("address") && items.size() >= MAX_ADDRESSES) {
                    throw new ProfileException(number, "Too many addresses");
                }
                items.add(new Item(part, number));
            }
        }
        return sections;
    }

    private static Peer peer(Section section, List<String> routes, Set<TunnelPolicy.Prefix> seen)
            throws ProfileException {
        WireGuardKey publicKey = key(section.required("publickey", "Missing PublicKey"));
        Item preshared = section.optional("presharedkey");
        WireGuardKey presharedKey = preshared == null ? null : key(preshared);

        Item endpoint = section.required("endpoint", "Missing Endpoint");
        int colon = endpoint.text.lastIndexOf(':');
        if (colon < 0) throw new ProfileException(endpoint.line, "Expected Endpoint with a port");
        String host = endpoint.text.substring(0, colon);
        boolean bracketed = host.startsWith("[") && host.endsWith("]");
        if (bracketed) host = host.substring(1, host.length() - 1);
        InetAddress address = unicast(new Item(host, endpoint.line));
        // Endpoints must be reachable outside the device without an interface scope.
        if (bracketed != address instanceof Inet6Address
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()) {
            throw new ProfileException(endpoint.line, "Unsupported Endpoint address");
        }
        int port = number(new Item(endpoint.text.substring(colon + 1), endpoint.line), 1, 65535);

        section.required("allowedips", "Missing AllowedIPs");
        List<TunnelPolicy.Prefix> allowed = new ArrayList<>();
        for (Item item : section.list("allowedips")) {
            String route = item.text;
            if (route.indexOf('/') < 0) route += route.indexOf(':') < 0 ? "/32" : "/128";
            TunnelPolicy.Prefix prefix;
            try {
                prefix = new TunnelPolicy.Prefix(route);
            } catch (IllegalArgumentException invalid) {
                throw new ProfileException(
                        item.line, "Expected numeric AllowedIPs without host bits");
            }
            if (NumericIp.isMapped(prefix.network)) {
                throw new ProfileException(item.line, "IPv4-mapped IPv6 is not supported");
            }
            if (!seen.add(prefix)) throw new ProfileException(item.line, "Repeated allowed IP");
            allowed.add(prefix);
            routes.add(route);
        }

        Item keepalive = section.optional("persistentkeepalive");
        boolean off = keepalive != null && keepalive.text.equalsIgnoreCase("off");
        int seconds = off ? 0 : number(keepalive, 0, 65535);
        return new Peer(publicKey, presharedKey, address, port, allowed, seconds);
    }

    private static TunnelPolicy.Config routing(
            String id, List<String> routes, Set<TunnelPolicy.Prefix> prefixes, List<Item> dns)
            throws ProfileException {
        List<String> servers = new ArrayList<>();
        Set<InetAddress> seen = new HashSet<>();
        // Keep precise line numbers without rebuilding the entire policy per resolver.
        for (Item item : dns) {
            InetAddress server = unicast(item);
            byte[] address = server.getAddress();
            if (!TunnelPolicy.Config.validResolver(server)
                    || !seen.add(server)
                    || prefixes.stream().noneMatch(prefix -> prefix.contains(address))) {
                throw new ProfileException(
                        item.line, "Expected distinct DNS servers inside AllowedIPs");
            }
            servers.add(item.text);
        }
        return new TunnelPolicy.Config(id, routes, servers);
    }

    private static List<Address> addresses(List<Item> items) throws ProfileException {
        List<Address> addresses = new ArrayList<>();
        Set<InetAddress> seen = new HashSet<>();
        for (Item item : items) {
            int slash = item.text.indexOf('/');
            String host = slash < 0 ? item.text : item.text.substring(0, slash);
            InetAddress address = unicast(new Item(host, item.line));
            int bits = address.getAddress().length * 8;
            int length =
                    slash < 0
                            ? bits
                            : number(new Item(item.text.substring(slash + 1), item.line), 1, bits);
            if (address.isLoopbackAddress() || !seen.add(address)) {
                throw new ProfileException(item.line, "Repeated or unusable Address");
            }
            addresses.add(new Address(address, length));
        }
        return addresses;
    }

    private static InetAddress unicast(Item item) throws ProfileException {
        InetAddress address;
        try {
            address = NumericIp.parse(item.text);
        } catch (IllegalArgumentException invalid) {
            throw new ProfileException(item.line, "Expected a numeric IP address");
        }
        boolean broadcast =
                address instanceof Inet4Address && Arrays.equals(address.getAddress(), BROADCAST);
        if (address.isAnyLocalAddress()
                || address.isMulticastAddress()
                || broadcast
                || NumericIp.isMapped(address)) {
            throw new ProfileException(item.line, "Expected a unicast IP address");
        }
        return address;
    }

    private static final byte[] BROADCAST = {-1, -1, -1, -1};

    private static WireGuardKey key(Item item) throws ProfileException {
        WireGuardKey key = WireGuardKey.decode(item.text);
        if (key == null) throw new ProfileException(item.line, "Invalid key");
        return key;
    }

    /** Returns 0 for an absent setting. */
    private static int number(Item item, int min, int max) throws ProfileException {
        if (item == null) return 0;
        int value = item.text.matches("0|[1-9][0-9]{0,4}") ? Integer.parseInt(item.text) : -1;
        if (value < min || value > max) {
            throw new ProfileException(item.line, "Number is invalid or out of range");
        }
        return value;
    }
}
