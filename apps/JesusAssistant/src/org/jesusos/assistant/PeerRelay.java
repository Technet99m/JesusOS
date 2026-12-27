package org.jesusos.assistant;

import android.content.Context;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Carries the runtime's connections to the linked machine under this app's local network grant,
 * which the runtime's own UID can't hold. The runtime asks for each connection over a channel
 * opened from here, so nothing listens. The runtime handles TLS, so only opaque bytes pass through.
 */
final class PeerRelay {
    private static final int OWNER = 5901;
    private static final LocalSocketAddress SERVICE =
            new LocalSocketAddress("org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT);

    // The same hosts the runtime accepts. IPv6 literals aren't among them.
    private static final Pattern ORIGIN =
            Pattern.compile(
                    "https://([a-zA-Z0-9][-a-zA-Z0-9.]*[a-zA-Z0-9])(?::([1-9][0-9]{0,4}))?");

    private static final int GO = 1;
    private static final int MAX_RELAYS = 8;
    private static final int WAIT_MS = 30000;
    private static final int DIAL_MS = 10000;
    private static final int GRACE_MS = 2000;
    private static final int RETRY_MIN_MS = 250;
    private static final int RETRY_MAX_MS = 2000;

    /** Every channel holds one, from before it connects until both its sockets are closed. */
    private static final Semaphore SLOTS = new Semaphore(MAX_RELAYS, true);

    /** By address. Guarded by PeerRelay.class, as are the lease counts. */
    private static final Map<String, Host> HOSTS = new HashMap<>();

    private static final ScheduledThreadPoolExecutor TIMER = timer();

    private PeerRelay() {}

    /**
     * Lets the runtime reach this origin until the lease is closed. Does no I/O itself.
     *
     * @param origin exactly https://host or https://host:port, as the user linked it
     * @throws IllegalArgumentException if the origin is anything else
     * @throws SecurityException if this product or user can't use the runtime
     */
    static Lease acquire(Context app, String origin) {
        if (!RuntimeProduct.owner(app)) throw new SecurityException();
        Matcher match = ORIGIN.matcher(origin);
        if (!match.matches()) throw new IllegalArgumentException();
        String name = match.group(1).toLowerCase(Locale.ROOT);
        int port = match.group(2) == null ? 443 : Integer.parseInt(match.group(2));
        if (name.length() > 253
                || name.equals("localhost")
                || name.endsWith(".localhost")
                || port > 65535) throw new IllegalArgumentException();
        String address = name + ":" + port;
        synchronized (PeerRelay.class) {
            Host host = HOSTS.get(address);
            if (host == null) {
                Context application = app.getApplicationContext();
                host = new Host(application == null ? app : application, name, port);
                host.waiter.start();
                HOSTS.put(address, host);
            }
            if (host.ending != null) host.ending.cancel(false);
            host.ending = null;
            host.leases++;
            return new Lease(host);
        }
    }

    /** Closing it again does nothing. */
    static final class Lease implements AutoCloseable {
        private Host host;

        private Lease(Host host) {
            this.host = host;
        }

        @Override
        public void close() {
            synchronized (PeerRelay.class) {
                if (host == null) return;
                Host released = host;
                host = null;
                if (--released.leases > 0) return;
                // The next screen often takes its lease just after the last one lets go.
                released.ending =
                        TIMER.schedule(() -> expire(released), GRACE_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private static void expire(Host host) {
        synchronized (PeerRelay.class) {
            if (host.leases > 0 || !HOSTS.remove(host.address, host)) return;
        }
        host.stop();
    }

    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor timer =
                new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "peer-relay-end"));
        timer.setKeepAliveTime(5, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    /** Keeps one channel waiting for the runtime while there is a lease and a free slot. */
    private static final class Host {
        private final Context app;
        private final String name;
        private final int port;
        private final String address;
        private final Thread waiter = new Thread(this::serve, "peer-relay-wait");

        // Guarded by PeerRelay.class.
        private int leases;
        private Future<?> ending;

        // Guarded by this.
        private final Set<Relay> relays = new HashSet<>();
        private boolean stopped;

        Host(Context app, String name, int port) {
            this.app = app;
            this.name = name;
            this.port = port;
            address = name + ":" + port;
        }

        void stop() {
            List<Relay> open;
            synchronized (this) {
                stopped = true;
                open = new ArrayList<>(relays);
            }
            // Ends a wait for a slot or a retry. Channels need their sockets shut down instead.
            waiter.interrupt();
            for (Relay relay : open) relay.cancel();
        }

        private synchronized boolean add(Relay relay) {
            return !stopped && relays.add(relay);
        }

        private synchronized void remove(Relay relay) {
            relays.remove(relay);
        }

        private synchronized boolean stopped() {
            return stopped;
        }

        private void serve() {
            int retry = RETRY_MIN_MS;
            try {
                while (!stopped()) {
                    SLOTS.acquire();
                    long start = SystemClock.elapsedRealtime();
                    if (offer()) {
                        retry = RETRY_MIN_MS;
                        continue;
                    }
                    long held = SystemClock.elapsedRealtime() - start;
                    if (held >= RETRY_MAX_MS) retry = RETRY_MIN_MS;
                    // An idle channel that ran its course is replaced at once.
                    if (held >= WAIT_MS - 1000) continue;
                    Thread.sleep(retry);
                    retry = Math.min(retry * 2, RETRY_MAX_MS);
                }
            } catch (InterruptedException ended) {
                // The last lease is gone.
            }
        }

        /** Takes over the caller's slot. Returns whether the runtime asked for a connection. */
        private boolean offer() {
            Relay relay = new Relay(this);
            boolean started = false;
            try {
                if (!add(relay) || !relay.await()) return false;
                new Thread(relay, "peer-relay").start();
                started = true;
                return true;
            } catch (IOException | RuntimeException unavailable) {
                // Not logged, because the message can name the machine.
                return false;
            } finally {
                if (!started) relay.release();
            }
        }
    }

    /** One channel to the runtime, and the connection it asks for. */
    private static final class Relay implements Runnable {
        private final Host host;
        private final LocalSocket channel = new LocalSocket();

        // Guarded by this.
        private Socket peer;
        private boolean cancelled, released;

        Relay(Host host) {
            this.host = host;
        }

        /** Returns whether the runtime wants a connection now. */
        boolean await() throws IOException {
            if (!RuntimeProduct.owner(host.app)) return false;
            channel.connect(SERVICE);
            // Any app can claim an abstract name, so check who is listening before sending.
            Credentials runtime = channel.getPeerCredentials();
            if (runtime == null || runtime.getUid() != OWNER) return false;
            channel.setSoTimeout(WAIT_MS);
            // A cancel before the connect had nothing to shut down.
            if (cancelled()) return false;
            // The address has only letters, digits, dots, hyphens and a colon.
            String line = "{\"operation\":\"peerChannel\",\"address\":\"" + host.address + "\"}\n";
            channel.getOutputStream().write(line.getBytes(StandardCharsets.US_ASCII));
            if (channel.getInputStream().read() != GO) return false;
            channel.setSoTimeout(0);
            return !cancelled();
        }

        @Override
        public void run() {
            Thread upload = null;
            try {
                Socket connected = dial();
                InputStream in = connected.getInputStream();
                OutputStream out = connected.getOutputStream();
                channel.getOutputStream().write(GO);
                Thread sender =
                        new Thread(
                                () -> {
                                    try {
                                        copy(channel.getInputStream(), out);
                                    } catch (IOException | RuntimeException lost) {
                                        // Either end hung up.
                                    } finally {
                                        cancel();
                                    }
                                },
                                "peer-relay-send");
                sender.start();
                upload = sender;
                copy(in, channel.getOutputStream());
            } catch (IOException | RuntimeException lost) {
                // The runtime sees the channel close. Not logged, as above.
            } finally {
                cancel();
                // The channel can only be closed once nothing else is using its descriptor.
                while (upload != null) {
                    try {
                        upload.join();
                        upload = null;
                    } catch (InterruptedException ignored) {
                        // The cancel above ends it.
                    }
                }
                release();
            }
        }

        private Socket dial() throws IOException {
            long end = SystemClock.elapsedRealtime() + DIAL_MS;
            List<InetAddress> addresses = new ArrayList<>();
            for (InetAddress address : InetAddress.getAllByName(host.name)) {
                if (remote(address)) addresses.add(address);
            }
            for (int i = 0; i < addresses.size(); i++) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                Socket next = new Socket(Proxy.NO_PROXY);
                synchronized (this) {
                    if (cancelled) {
                        close(next);
                        break;
                    }
                    peer = next;
                }
                try {
                    // Leave time for the other addresses. Android refuses this without the grant.
                    int timeout = (int) Math.max(1, left / (addresses.size() - i));
                    next.connect(new InetSocketAddress(addresses.get(i), host.port), timeout);
                    // This device may have been given the address since it was checked.
                    if (next.getInetAddress().equals(next.getLocalAddress()))
                        throw new IOException();
                    next.setTcpNoDelay(true);
                    next.setKeepAlive(true);
                    return next;
                } catch (IOException unreachable) {
                    close(next);
                }
            }
            throw new IOException();
        }

        private synchronized boolean cancelled() {
            return cancelled;
        }

        /** Wakes whatever is blocked on either socket. Closing the channel alone wouldn't. */
        synchronized void cancel() {
            cancelled = true;
            if (peer != null) close(peer);
            if (released) return;
            try {
                channel.shutdownInput();
            } catch (IOException | RuntimeException ended) {
                // It never connected, or has ended already.
            }
            try {
                channel.shutdownOutput();
            } catch (IOException | RuntimeException ended) {
                // As above.
            }
        }

        /** Called once, by the last thread to use the channel. */
        void release() {
            synchronized (this) {
                released = true;
                if (peer != null) close(peer);
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // Nothing is left to release.
                }
            }
            host.remove(this);
            SLOTS.release();
        }
    }

    /** Whether the address can be another machine. A name can resolve to anything. */
    private static boolean remote(InetAddress address) throws IOException {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isMulticastAddress()) return false;
        if (address instanceof Inet6Address && ((Inet6Address) address).isIPv4CompatibleAddress())
            return false;
        if (address instanceof Inet4Address) {
            byte[] bytes = address.getAddress();
            if (bytes[0] == 0 || (bytes[0] & bytes[1] & bytes[2] & bytes[3]) == -1) return false;
        }
        return NetworkInterface.getByInetAddress(address) == null;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[16384];
        for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing is left to release.
        }
    }
}
