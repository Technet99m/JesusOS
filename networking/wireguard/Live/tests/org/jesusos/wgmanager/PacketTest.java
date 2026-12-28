package org.jesusos.wgmanager;

import java.net.InetAddress;
import java.util.Arrays;

public final class PacketTest {
    private static void check(boolean test) {
        if (!test) throw new AssertionError();
    }

    private static int checksum(byte[] data, int start, int length, int sum) {
        for (int i = start; i < start + length; i += 2)
            sum += ((data[i] & 255) << 8) + (data[i + 1] & 255);
        while (sum > 65535) sum = (sum & 65535) + (sum >>> 16);
        return 65535 - sum;
    }

    private static void put(byte[] data, int start, int word) {
        data[start] = (byte) (word >>> 8);
        data[start + 1] = (byte) word;
    }

    private static void exercise(boolean ipv4, boolean inbound, int proto) throws Exception {
        byte[] profile = InetAddress.getByName(ipv4 ? "10.73.1.2" : "fd73:1::2").getAddress();
        byte[] virtual = ipv4 ? Packet.V4 : Packet.V6;
        byte[] from = inbound ? profile : virtual;
        byte[] expected = inbound ? virtual : profile;
        InetAddress remote = InetAddress.getByName(ipv4 ? "10.73.1.1" : "fd73:1::1");
        int transport = ipv4 ? 20 : 40, source = ipv4 ? 12 : 8;
        int local = inbound ? source + from.length : source;
        byte[] frame = new byte[transport + 20];
        frame[0] = (byte) (ipv4 ? 0x45 : 0x60);
        put(frame, ipv4 ? 2 : 4, ipv4 ? frame.length : 20);
        frame[ipv4 ? 9 : 6] = (byte) proto;
        System.arraycopy(from, 0, frame, local, from.length);
        System.arraycopy(
                remote.getAddress(),
                0,
                frame,
                inbound ? source : source + from.length,
                from.length);
        if (ipv4) put(frame, 10, checksum(frame, 0, 20, 0));
        if (proto == 17) put(frame, transport + 4, 20);
        int checkAt = transport + (proto == 17 ? 6 : 16);
        put(frame, checkAt, checksum(frame, source, frame.length - source, proto + 20));
        Packet packet = new Packet(frame, frame.length);
        check(remote.equals(packet.remote(inbound)));
        check(packet.translate(inbound, profile, profile));
        check(Arrays.equals(expected, Arrays.copyOfRange(frame, local, local + expected.length)));
        check(!ipv4 || checksum(frame, 0, 20, 0) == 0);
        check(checksum(frame, source, frame.length - source, proto + 20) == 0);
        check(!packet.translate(inbound, profile, profile));
        check(new Packet(frame, frame.length - 1).remote(inbound) == null);
        if (ipv4) {
            frame[6] = 0x20;
            check(new Packet(frame, frame.length).remote(inbound) == null);
        }
    }

    public static void main(String[] args) throws Exception {
        for (boolean ipv4 : new boolean[] {true, false})
            for (boolean inbound : new boolean[] {true, false})
                for (int protocol : new int[] {6, 17}) exercise(ipv4, inbound, protocol);
        System.out.println("Dual-stack packet translation passed");
    }
}
