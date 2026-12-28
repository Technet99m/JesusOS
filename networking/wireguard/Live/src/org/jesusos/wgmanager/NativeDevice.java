package org.jesusos.wgmanager;

import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import org.jesusos.wireguard.TunnelBackend;
import org.jesusos.wireguard.TunnelPolicy;
import org.jesusos.wireguard.TunnelProfile;
import org.jesusos.wireguard.WireGuardKey;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.Inet6Address;
import java.util.Arrays;

final class NativeDevice {
    static {
        System.loadLibrary("wg");
    }

    private static native long open(int fd, int port);

    private static native int socket(long id, boolean ipv6);

    private static native boolean configure(long id, String config);

    private static native long[] stats(long id);

    private static native void close(long id);

    final TunnelPolicy.Attempt attempt;
    final FileDescriptor channel = new FileDescriptor();
    private final TunnelBackend.Events events;
    private long handle;
    private byte[] v4, v6;
    private long lastTx, lastRx;

    NativeDevice(
            VpnService service,
            TunnelPolicy.Attempt attempt,
            TunnelProfile profile,
            TunnelBackend.Events events) {
        this.attempt = attempt;
        this.events = events;
        for (TunnelProfile.Address a : profile.addresses) {
            if (a.address instanceof Inet6Address) v6 = a.address.getAddress();
            else v4 = a.address.getAddress();
        }
        FileDescriptor other = new FileDescriptor();
        boolean ready = false;
        try {
            // Preserve packet boundaries and signal POLLHUP on native close, even when idle.
            Os.socketpair(
                    OsConstants.AF_UNIX,
                    OsConstants.SOCK_SEQPACKET | OsConstants.SOCK_NONBLOCK,
                    0,
                    channel,
                    other);
            handle = open(ParcelFileDescriptor.dup(other).detachFd(), profile.listenPort);
            if (handle == 0
                    || !service.protect(socket(handle, false))
                    || !service.protect(socket(handle, true))
                    || !configure(handle, config(profile))) throw new IllegalStateException();
            ready = true;
        } catch (ErrnoException | IOException failure) {
            throw new IllegalStateException();
        } finally {
            release(other);
            if (!ready) shutdown();
        }
    }

    private static void release(FileDescriptor fd) {
        if (fd.valid())
            try {
                Os.close(fd);
            } catch (ErrnoException ignored) {
            }
    }

    void shutdown() {
        if (handle != 0) close(handle);
        handle = 0;
        release(channel);
    }

    boolean translate(Packet packet, boolean inbound) {
        return packet.translate(inbound, v4, v6);
    }

    long sample() {
        long[] values = stats(handle);
        if (values[1] >= lastTx && values[2] >= lastRx) {
            events.traffic(attempt, values[1] - lastTx, values[2] - lastRx);
            lastTx = values[1];
            lastRx = values[2];
        }
        return values[0];
    }

    private static void key(StringBuilder out, String field, WireGuardKey value) {
        byte[] bytes = value.copyBytes();
        try {
            out.append(field).append('=');
            for (byte b : bytes)
                out.append(Character.forDigit((b & 255) >>> 4, 16))
                        .append(Character.forDigit(b & 15, 16));
            out.append('\n');
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String config(TunnelProfile profile) {
        StringBuilder out = new StringBuilder();
        key(out, "private_key", profile.privateKey);
        for (TunnelProfile.Peer peer : profile.peers) {
            key(out, "public_key", peer.publicKey);
            if (peer.presharedKey != null) key(out, "preshared_key", peer.presharedKey);
            String host = peer.endpointAddress.getHostAddress();
            if (peer.endpointAddress instanceof Inet6Address) host = "[" + host + "]";
            out.append("endpoint=").append(host).append(':').append(peer.endpointPort).append('\n');
            for (TunnelPolicy.Prefix prefix : peer.allowedIps)
                out.append("allowed_ip=")
                        .append(prefix.network.getHostAddress())
                        .append('/')
                        .append(prefix.length)
                        .append('\n');
            out.append("persistent_keepalive_interval=")
                    .append(peer.persistentKeepalive)
                    .append('\n');
        }
        return out.toString();
    }
}
