package org.jesusos.wireguard;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Independent lifecycle for each imported configuration on one Android profile.
 *
 * <p>Routes are reserved before a device starts and released only after it stops. A connecting,
 * failed or blocked tunnel therefore drops its traffic instead of letting it fall through.
 */
public final class TunnelController {
    private static final class Entry {
        final TunnelProfile profile;
        /** The attempt whose device may still exist, or null once it has been released. */
        TunnelPolicy.Attempt device;

        Entry(TunnelProfile profile) {
            this.profile = profile;
        }
    }

    private final TunnelBackend backend;
    private final TunnelPolicy policy = new TunnelPolicy();
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /** Stale reports are identified by attempt, so a late one cannot affect a restarted tunnel. */
    private final TunnelBackend.Events events =
            new TunnelBackend.Events() {
                @Override
                public void online(TunnelPolicy.Attempt attempt) {
                    synchronized (TunnelController.this) {
                        policy.online(attempt);
                    }
                }

                @Override
                public void failed(TunnelPolicy.Attempt attempt) {
                    synchronized (TunnelController.this) {
                        policy.fail(attempt);
                        Entry entry = entries.get(attempt.id);
                        if (entry != null && entry.device == attempt) entry.device = null;
                    }
                }

                @Override
                public void traffic(TunnelPolicy.Attempt attempt, long txBytes, long rxBytes) {
                    synchronized (TunnelController.this) {
                        policy.record(attempt, txBytes, rxBytes);
                    }
                }
            };

    public TunnelController(TunnelBackend backend) {
        this.backend = backend;
    }

    /** Save a disabled configuration. Each one must bring its own ID and private key. */
    public synchronized void add(TunnelProfile profile) {
        if (entries.containsKey(profile.id)) {
            throw new IllegalArgumentException("Tunnel ID already exists");
        }
        for (Entry entry : entries.values()) {
            if (entry.profile.privateKey.matches(profile.privateKey)) {
                throw new IllegalArgumentException("Private key already used by another tunnel");
            }
        }
        entries.put(profile.id, new Entry(profile));
    }

    /** Forget a configuration that is already disabled. */
    public synchronized void remove(String id) {
        if (entry(id).device != null || isEnabled(id)) {
            throw new IllegalStateException("Disable the tunnel before removing it");
        }
        entries.remove(id);
    }

    public synchronized List<String> ids() {
        return Collections.unmodifiableList(new ArrayList<>(entries.keySet()));
    }

    /**
     * Reserve routes, then start this tunnel. Conflicts are rejected before touching the backend. A
     * backend start failure leaves the tunnel {@code FAILED} with its routes reserved.
     */
    public synchronized void enable(String id) {
        Entry entry = entry(id);
        int port = entry.profile.listenPort;
        for (Entry other : entries.values()) {
            if (port != 0
                    && other != entry
                    && other.profile.listenPort == port
                    && isEnabled(other.profile.id)) {
                throw new IllegalArgumentException("ListenPort already used by an enabled tunnel");
            }
        }
        TunnelPolicy.Attempt attempt = policy.start(entry.profile.routing);
        try {
            backend.capture(policy.capture());
        } catch (RuntimeException failure) {
            policy.stop(id);
            throw new IllegalStateException("Could not reserve tunnel routes");
        }
        launch(entry, attempt);
    }

    /** Start a fresh device for a failed tunnel. Its routes stay reserved throughout. */
    public synchronized void retry(String id) {
        Entry entry = entry(id);
        launch(entry, policy.retry(id));
    }

    /** Replace an up, connecting or blocked device in place. Retain all capture and counters. */
    public synchronized void restart(String id) {
        Entry entry = entry(id);
        TunnelPolicy.State state = policy.status(id).state;
        if (state == TunnelPolicy.State.STOPPED || state == TunnelPolicy.State.FAILED) {
            throw new IllegalStateException("Only an active or blocked tunnel can restart");
        }
        // Drop before stopping. If stop fails, keep the old device tracked and blocked.
        block(id);
        launch(entry, policy.restart(id));
    }

    /**
     * Stop the device but keep dropping its traffic until {@link #restart} or {@link #disable}.
     * Returns false if the tunnel is not enabled.
     */
    public synchronized boolean block(String id) {
        Entry entry = entry(id);
        if (!isEnabled(id)) return false;
        policy.block(id);
        release(entry);
        return true;
    }

    /**
     * Stop the device, then release its routes. If either step fails, the tunnel stays blocked and
     * this can be called again. Returns false if the tunnel is not enabled.
     */
    public synchronized boolean disable(String id) {
        if (!block(id)) return false;
        try {
            backend.capture(policy.captureWithout(id));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Could not release tunnel routes");
        }
        policy.stop(id);
        return true;
    }

    /**
     * End this session after Android withdraws VPN authorization. The platform has already removed
     * capture. Attempts to stop every device. Returns false if any remain, and can be called again.
     * Reauthorization needs a new controller.
     */
    public synchronized boolean revoke() {
        policy.revoke();
        boolean released = true;
        for (Entry entry : entries.values()) {
            try {
                release(entry);
            } catch (IllegalStateException failure) {
                released = false;
            }
        }
        return released;
    }

    public synchronized TunnelPolicy.Status status(String id) {
        entry(id);
        return policy.status(id);
    }

    /** Per-packet decision. A forwarded packet must go to the device of the returned attempt. */
    public TunnelPolicy.Decision route(InetAddress destination) {
        return policy.route(destination);
    }

    /** Gate each decrypted packet before delivery, including packets from a default tunnel. */
    public boolean accepts(TunnelPolicy.Attempt attempt, InetAddress source) {
        return policy.accepts(attempt, source);
    }

    private Entry entry(String id) {
        Entry entry = entries.get(id);
        if (entry == null) throw new IllegalArgumentException("Unknown tunnel ID");
        return entry;
    }

    private boolean isEnabled(String id) {
        return policy.status(id).state != TunnelPolicy.State.STOPPED;
    }

    private void launch(Entry entry, TunnelPolicy.Attempt attempt) {
        entry.device = attempt;
        try {
            backend.start(attempt, entry.profile, events);
        } catch (RuntimeException failure) {
            events.failed(attempt);
        }
    }

    private void release(Entry entry) {
        if (entry.device == null) return;
        try {
            backend.stop(entry.device);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Could not stop the tunnel device");
        }
        entry.device = null;
    }
}
