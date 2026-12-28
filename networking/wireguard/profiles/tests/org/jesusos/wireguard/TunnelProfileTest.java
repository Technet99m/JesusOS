package org.jesusos.wireguard;

import static org.jesusos.wireguard.Fixtures.check;
import static org.jesusos.wireguard.Fixtures.rejected;

import java.util.Arrays;
import java.util.Base64;
import java.util.StringJoiner;

public final class TunnelProfileTest {
    private static final Fixtures.Keys CLIENT = new Fixtures.Keys();
    private static final Fixtures.Keys SERVER = new Fixtures.Keys();
    private static final Fixtures.Keys OTHER = new Fixtures.Keys();
    private static final String GOOD = Fixtures.peerFile(CLIENT, SERVER, 1, 51820);

    /** Expect this fixed reason at this line, with no input echoed anywhere in the failure. */
    private static void bad(int line, String reason, String text) {
        ProfileException e =
                rejected(ProfileException.class, () -> TunnelProfile.parse("bad", text));
        if (e.line != line || !e.getMessage().startsWith(reason)) {
            throw new AssertionError("Expected " + reason + " at " + line + ", got " + e);
        }
        check(e.getCause() == null && e.getSuppressed().length == 0);
        for (String secret : new String[] {CLIENT.secret, SERVER.shared, OTHER.secret, "canary"}) {
            check(!e.toString().contains(secret));
        }
    }

    private static String swap(String from, String to) {
        check(GOOD.contains(from));
        return GOOD.replace(from, to);
    }

    /** Lines 6 and later are the peer section. Extra peer settings land on line 11. */
    private static String append(String line) {
        return GOOD + line + "\n";
    }

    private static void acceptsPeerFixture() throws ProfileException {
        TunnelProfile p = TunnelProfile.parse("a", GOOD);
        check(Fixtures.encode(p.privateKey.copyBytes()).equals(CLIENT.secret));
        // Compare against independently generated JCA public keys without printing key material.
        check(p.privateKey.matches(WireGuardKey.decode(CLIENT.shared)));
        check(!p.privateKey.matches(WireGuardKey.decode(OTHER.shared)));
        check(p.addresses.size() == 2 && p.addresses.get(1).prefixLength == 128);
        check(p.mtu == 1280 && p.listenPort == 0 && p.peers.size() == 1);
        TunnelProfile.Peer peer = p.peers.get(0);
        check(Fixtures.encode(peer.publicKey.copyBytes()).equals(SERVER.shared));
        check(peer.presharedKey == null && peer.persistentKeepalive == 5);
        check(peer.endpointAddress.getHostAddress().equals("10.0.2.2"));
        check(peer.endpointPort == 51820 && peer.allowedIps.equals(p.routing.prefixes));
        check(!(p + "" + p.privateKey + peer).contains(CLIENT.secret));
        // The key hands out copies only.
        Arrays.fill(p.privateKey.copyBytes(), (byte) 0);
        check(Fixtures.encode(p.privateKey.copyBytes()).equals(CLIENT.secret));
    }

    private static void acceptsSyntaxVariants() throws ProfileException {
        String text =
                "# comment with unicode \u2603\r\n[peer]\r\npublickey="
                        + SERVER.shared
                        + " # trailing\r\nPresharedKey = "
                        + OTHER.secret
                        + "\r\nAllowedIPs = 0.0.0.0/0\r\nALLOWEDIPS = ::/0, 10.9.0.1\r\n"
                        + "Endpoint = [2001:db8::1]:443\r\nPersistentKeepalive = off\r\n"
                        + "[Peer]\r\nPublicKey = "
                        + OTHER.shared
                        + "\r\nAllowedIPs = 10.9.0.0/16\r\nEndpoint = 192.0.2.1:1\r\n"
                        + "[INTERFACE]\r\n\tPrivateKey = "
                        + CLIENT.secret
                        + "\r\nAddress = 10.9.0.2\r\nAddress = 10.9.1.2/16\r\nListenPort = 7\r\n"
                        + "DNS = 10.9.0.1, 2001:db8::53";
        TunnelProfile p = TunnelProfile.parse("multi", text);
        check(p.peers.size() == 2 && p.mtu == 0 && p.listenPort == 7);
        TunnelProfile.Peer peer = p.peers.get(0);
        check(Fixtures.encode(peer.presharedKey.copyBytes()).equals(OTHER.secret));
        check(peer.allowedIps.size() == 3 && peer.allowedIps.get(2).length == 32);
        check(peer.persistentKeepalive == 0 && peer.endpointPort == 443);
        check(p.peers.get(1).allowedIps.size() == 1);
        check(p.routing.prefixes.size() == 4 && p.routing.resolvers.size() == 2);
        check(p.addresses.get(0).prefixLength == 32 && p.addresses.get(1).prefixLength == 16);
    }

    private static void rejectsStructure() {
        bad(0, "Missing [Interface]", "");
        bad(0, "Missing [Peer]", GOOD.substring(0, GOOD.indexOf("[Peer]")));
        bad(11, "Expected only one", append("[Interface]"));
        bad(1, "Expected a section", "canary\n" + GOOD);
        bad(11, "Expected a section", append("[canary]"));
        bad(11, "Expected a section", append("canary"));
        bad(11, "Unexpected character", append("\u0000"));
        bad(11, "Unexpected character", append("\u00a0"));
        bad(11, "Unexpected character", append("x\ry"));
        bad(1, "Unexpected character", "\ufeff" + GOOD);
        bad(0, "Configuration is too large", GOOD + "#".repeat(64 * 1024));
        for (String hook : new String[] {"PreUp", "postup", "PreDown", "PostDown"}) {
            bad(4, "Shell hooks", swap("MTU = 1280", hook + " = canary"));
            bad(11, "Shell hooks", append(hook + " = canary"));
        }
        for (String name : new String[] {"Table", "FwMark", "SaveConfig", "canary", "Endpoint"}) {
            bad(4, "Unsupported setting", swap("MTU = 1280", name + " = off"));
        }
        bad(11, "Unsupported setting", append("PrivateKey = " + CLIENT.secret));
        bad(11, "Unsupported setting", append("= canary"));
        for (String id : new String[] {null, "", "../a", "a b"}) {
            rejected(IllegalArgumentException.class, () -> TunnelProfile.parse(id, GOOD));
        }
    }

    private static void rejectsKeys() {
        bad(1, "Missing PrivateKey", swap("PrivateKey = " + CLIENT.secret, ""));
        bad(6, "Missing PublicKey", swap("PublicKey = " + SERVER.shared, ""));
        bad(11, "Repeated setting", append("PublicKey = " + SERVER.shared));
        String second = GOOD.substring(GOOD.indexOf("[Peer]"));
        second = second.replace("10.73.1.0/24", "10.74.0.0/16").replace("fd73:1::/64", "fd74::/64");
        bad(11, "Duplicate peer PublicKey", append(second));
        byte[] raw = Base64.getDecoder().decode(CLIENT.secret);
        // Set a padding bit that a lenient decoder ignores.
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        char loose = alphabet.charAt(alphabet.indexOf(CLIENT.secret.charAt(42)) + 1);
        for (String key :
                new String[] {
                    "canary",
                    CLIENT.secret.substring(0, 43),
                    CLIENT.secret + "=",
                    CLIENT.secret.substring(0, 42) + loose + "=",
                    "-" + CLIENT.secret.substring(1),
                    Fixtures.encode(new byte[32]),
                    Fixtures.encode(Arrays.copyOf(raw, 31)),
                    Fixtures.encode(Arrays.copyOf(raw, 33))
                }) {
            bad(2, "Invalid key", swap(CLIENT.secret, key));
            bad(7, "Invalid key", swap(SERVER.shared, key));
            bad(11, "Invalid key", append("PresharedKey = " + key));
        }
        bad(2, "Empty value", swap(CLIENT.secret, ""));
    }

    private static void rejectsNetworkValues() {
        String address = "10.73.1.2/32";
        bad(1, "Missing Address", swap("Address = " + address + ", fd73:1::2/128", ""));
        bad(3, "Repeated or unusable", swap(address, "fd73:1:0::2/64"));
        bad(3, "Repeated or unusable", swap(address, "127.0.0.2/8"));
        bad(3, "Number", swap(address, "10.73.1.2/33"));
        bad(3, "Number", swap(address, "10.73.1.2/0"));
        bad(3, "Expected a unicast", swap(address, "0.0.0.0/0"));
        bad(3, "Expected a unicast", swap(address, "::ffff:10.73.1.2/128"));
        bad(3, "Empty value", swap(address, ""));
        for (String mtu : new String[] {"1279", "65536", "01400", "-1", "+1400", "canary"}) {
            bad(4, "Number", swap("1280", mtu));
        }
        bad(4, "Number", swap("MTU = 1280", "ListenPort = 65536"));
        for (String dns : new String[] {"canary.invalid", "10.73.01.1", "10.73.1.1/32"}) {
            bad(4, "Expected a numeric", swap("MTU = 1280", "DNS = " + dns));
        }
        bad(4, "Expected distinct DNS", swap("MTU = 1280", "DNS = 192.0.2.53"));
        bad(4, "Expected distinct DNS", swap("MTU = 1280", "DNS = 10.73.1.1, 10.73.1.1"));

        bad(5, "Expected distinct DNS", swap("MTU = 1280", "DNS = 10.73.1.1\nDNS = 192.0.2.53"));
        bad(5, "Expected distinct DNS", swap("MTU = 1280", "DNS = fd73:1::53\nDNS = fd73:1:0::53"));
        bad(
                4,
                "Expected distinct DNS",
                swap("MTU = 1280", "DNS = 169.254.12.1").replace("10.73.1.0/24", "0.0.0.0/0"));

        String route = "10.73.1.0/24";
        bad(6, "Missing AllowedIPs", swap("AllowedIPs = " + route + ", fd73:1::/64", ""));
        bad(8, "Expected numeric AllowedIPs", swap(route, "10.73.1.1/24"));
        bad(8, "Expected numeric AllowedIPs", swap(route, "canary"));
        bad(8, "Expected numeric AllowedIPs", swap(route, "+" + route));
        bad(8, "Repeated allowed IP", swap(route, "fd73:1:0::/64"));
        bad(8, "IPv4-mapped", swap(route, "::ffff:10.73.1.0/120"));
        String second = GOOD.substring(GOOD.indexOf("[Peer]"));
        bad(13, "Repeated allowed IP", append(second.replace(SERVER.shared, OTHER.shared)));

        String endpoint = "10.0.2.2:51820";
        bad(6, "Missing Endpoint", swap("Endpoint = " + endpoint, ""));
        bad(9, "Expected a numeric", swap(endpoint, "canary.invalid:51820"));
        bad(9, "Expected Endpoint with", swap(endpoint, "10.0.2.2"));
        bad(9, "Unsupported Endpoint", swap(endpoint, "2001:db8::1:51820"));
        bad(9, "Unsupported Endpoint", swap(endpoint, "[10.0.2.2]:51820"));
        for (String host :
                new String[] {
                    "127.0.0.1", "127.99.1.2", "169.254.12.34", "[::1]", "[fe80::1]", "[febf::2]"
                }) {
            bad(9, "Unsupported Endpoint", swap(endpoint, host + ":51820"));
        }
        bad(9, "Expected a numeric", swap(endpoint, "[fe80::1%eth0]:51820"));
        for (String host : new String[] {"0.0.0.0", "255.255.255.255", "[ff02::1]"}) {
            bad(9, "Expected a unicast", swap(endpoint, host + ":51820"));
        }
        for (String port : new String[] {"0", "65536", "", "080", "canary"}) {
            bad(9, "Number", swap(endpoint, "10.0.2.2:" + port));
        }
        bad(10, "Number", swap("Keepalive = 5", "Keepalive = 65536"));
    }

    private static String hosts(String subnet, int count) {
        StringJoiner hosts = new StringJoiner(", ");
        for (int i = 0; i < count; i++) hosts.add(subnet + i);
        return hosts.toString();
    }

    private static void boundsImportWork() throws ProfileException {
        String dns = swap("MTU = 1280", "DNS = " + hosts("10.73.1.", 8));
        check(TunnelProfile.parse("dns", dns).routing.resolvers.size() == 8);
        bad(6, "Too many DNS", dns.replace("[Peer]", "DNS = 10.73.1.9\n[Peer]"));
        bad(
                4,
                "Too many DNS",
                swap("MTU = 1280", "DNS = " + "10.73.1.1,".repeat(5000) + "10.73.1.2"));

        String addresses = swap("10.73.1.2/32, fd73:1::2/128", hosts("10.77.1.", 32));
        check(TunnelProfile.parse("addresses", addresses).addresses.size() == 32);
        bad(4, "Too many addresses", addresses.replace("MTU = 1280", "Address = 10.77.1.32"));

        String routes = swap("10.73.1.0/24, fd73:1::/64", hosts("10.76.1.", 256));
        check(TunnelProfile.parse("routes", routes).routing.prefixes.size() == 256);
        bad(11, "Too many allowed IPs", routes + "AllowedIPs = 10.76.2.1\n");
        bad(
                13,
                "Too many allowed IPs",
                routes + "[Peer]\nPublicKey = " + OTHER.shared + "\nAllowedIPs = 10.76.2.1\n");

        StringBuilder peers = new StringBuilder(GOOD.substring(0, GOOD.indexOf("[Peer]")));
        for (int i = 1; i <= 32; i++) {
            peers.append("[Peer]\nPublicKey = ")
                    .append(new Fixtures.Keys().shared)
                    .append("\nEndpoint = 10.0.2.2:51820\nAllowedIPs = 10.78.0.")
                    .append(i)
                    .append('\n');
        }
        check(TunnelProfile.parse("peers", peers.toString()).peers.size() == 32);
        bad(134, "Too many peers", peers + "[Peer]\n");
    }

    public static void main(String[] args) throws ProfileException {
        acceptsPeerFixture();
        acceptsSyntaxVariants();
        rejectsStructure();
        rejectsKeys();
        rejectsNetworkValues();
        boundsImportWork();
        System.out.println("TunnelProfileTest passed");
    }
}
