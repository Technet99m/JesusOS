package org.jesusos.wireguard;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/** Strict numeric input only. Never pass configuration strings to a name resolver. */
final class NumericIp {
    private NumericIp() {}

    static boolean isMapped(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length != 16 || bytes[10] != -1 || bytes[11] != -1) return false;
        for (int i = 0; i < 10; i++) if (bytes[i] != 0) return false;
        return true;
    }

    static InetAddress parse(String text) {
        if (text == null || text.length() > 45) throw invalid();
        try {
            if (text.indexOf(':') < 0) return InetAddress.getByAddress(ipv4(text));
            if (text.contains(".")) {
                int offset = text.lastIndexOf(':') + 1;
                byte[] tail = ipv4(text.substring(offset));
                text = text.substring(0, offset) + pair(tail, 0) + ":" + pair(tail, 2);
            }
            String[] halves = text.split("::", -1);
            if (halves.length > 2) throw invalid();
            String[] left = groups(halves[0]);
            String[] right = halves.length == 2 ? groups(halves[1]) : new String[0];
            if (halves.length == 1 ? left.length != 8 : left.length + right.length >= 8) {
                throw invalid();
            }
            byte[] bytes = new byte[16];
            write(left, bytes, 0);
            write(right, bytes, 16 - 2 * right.length);
            // Preserve the address family even for IPv4-mapped IPv6 literals.
            return Inet6Address.getByAddress(null, bytes, -1);
        } catch (UnknownHostException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String pair(byte[] bytes, int start) {
        return Integer.toHexString(((bytes[start] & 255) << 8) | (bytes[start + 1] & 255));
    }

    private static String[] groups(String text) {
        return text.isEmpty() ? new String[0] : text.split(":", -1);
    }

    private static void write(String[] groups, byte[] bytes, int offset) {
        for (String group : groups) {
            if (!group.matches("[0-9A-Fa-f]{1,4}")) throw invalid();
            int value = Integer.parseInt(group, 16);
            bytes[offset++] = (byte) (value >>> 8);
            bytes[offset++] = (byte) value;
        }
    }

    private static byte[] ipv4(String text) {
        String[] octets = text.split("\\.", -1);
        if (octets.length != 4) throw invalid();
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) bytes[i] = (byte) decimal(octets[i], 255);
        return bytes;
    }

    static int decimal(String text, int max) {
        if (!text.matches("0|[1-9][0-9]{0,2}")) throw invalid();
        int value = Integer.parseInt(text);
        if (value > max) throw invalid();
        return value;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException(
                "Expected a numeric IPv4 or IPv6 literal and valid prefix length");
    }
}
