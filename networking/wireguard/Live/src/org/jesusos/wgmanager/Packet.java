package org.jesusos.wgmanager;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/** Stateless one-to-one address mapping between Android's TUN and a profile. */
final class Packet {
    static final byte[] V4 = {(byte) 192, 0, 2, (byte) 254};
    static final byte[] V6 = {
        (byte) 0xfd, 0x73, (byte) 0xff, (byte) 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2
    };
    private final byte[] data;
    private final int length, width, source, transport, protocol;

    Packet(byte[] data, int length) {
        this.data = data;
        this.length = length;
        if (length >= 20 && data[0] == 0x45 && word(2) == length && (word(6) & 0x3fff) == 0) {
            width = 4;
            source = 12;
            transport = 20;
            protocol = data[9] & 255;
        } else if (length >= 40 && (data[0] & 0xf0) == 0x60 && word(4) + 40 == length) {
            width = 16;
            source = 8;
            transport = 40;
            protocol = data[6] & 255;
        } else {
            width = source = transport = protocol = 0;
        }
    }

    InetAddress remote(boolean inbound) {
        if (width == 0) return null;
        int at = inbound ? source : source + width;
        try {
            InetAddress addr = InetAddress.getByAddress(Arrays.copyOfRange(data, at, at + width));
            return addr.getAddress().length == width ? addr : null;
        } catch (UnknownHostException impossible) {
            throw new AssertionError();
        }
    }

    boolean translate(boolean inbound, byte[] v4, byte[] v6) {
        if (width == 0) return false;
        byte[] local = width == 4 ? V4 : V6;
        byte[] profile = width == 4 ? v4 : v6;
        if (profile == null) return false;
        int at = inbound ? source + width : source;
        byte[] from = inbound ? profile : local;
        byte[] to = inbound ? local : profile;
        for (int i = 0; i < width; i++) if (data[at + i] != from[i]) return false;
        int check;
        if (protocol == 6 && length >= transport + 20) check = transport + 16;
        else if (protocol == 17 && length >= transport + 8) check = transport + 6;
        else if (width == 16
                && protocol == 58
                && length >= 48
                && (data[40] == (byte) 128 || data[40] == (byte) 129)) check = transport + 2;
        else if (width == 4 && protocol == 1 && length >= 28 && (data[20] == 8 || data[20] == 0))
            check = -1;
        else return false; // No fragments, IP options, extension headers or embedded ICMP errors.
        int delta = 0;
        for (int i = 0; i < width; i += 2) {
            delta += 65535 - word(at + i) + ((to[i] & 255) << 8) + (to[i + 1] & 255);
        }
        if (width == 4) adjust(10, delta, false);
        if (check >= 0) {
            if (protocol != 17 || word(check) != 0) adjust(check, delta, protocol == 17);
            else if (width == 16) return false;
        }
        System.arraycopy(to, 0, data, at, width);
        return true;
    }

    private int word(int pos) {
        return ((data[pos] & 255) << 8) + (data[pos + 1] & 255);
    }

    // Incremental one's-complement update, RFC 1624.
    private void adjust(int pos, int delta, boolean udp) {
        int sum = 65535 - word(pos) + delta;
        while (sum > 65535) sum = (sum & 65535) + (sum >>> 16);
        int checksum = 65535 - sum;
        if (udp && checksum == 0) checksum = 65535;
        data[pos] = (byte) (checksum >>> 8);
        data[pos + 1] = (byte) checksum;
    }
}
