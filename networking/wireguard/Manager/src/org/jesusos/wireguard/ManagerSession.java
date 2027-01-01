package org.jesusos.wireguard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** One manager session. Access serially, off the UI thread. Only approved imports survive. */
public final class ManagerSession {
    public interface Vault {
        List<String> ids() throws StoreException;

        TunnelProfile load(String id) throws StoreException;

        void save(String id, String text) throws ProfileException, StoreException;

        void remove(String id) throws StoreException;
    }

    public enum State {
        STOPPED,
        RUNNING,
        FAILED,
        BLOCKED,
        UNREADABLE,
        UNAVAILABLE
    }

    public enum Action {
        START,
        RESTART,
        STOP,
        DELETE
    }

    /**
     * The UI can name an entry only by its assigned slot. Reusing a slot invalidates stale clicks.
     */
    public static final class Row {
        public final int number;
        public final State state;
        public final int run;
        /** Zero when the saved profile could not be read. */
        public final int peers;

        public final int routes;

        private Row(int number, State state, int run, int peers, int routes) {
            this.number = number;
            this.state = state;
            this.run = run;
            this.peers = peers;
            this.routes = routes;
        }

        public boolean allows(Action action) {
            switch (action) {
                case START:
                    return state == State.STOPPED;
                case RESTART:
                case STOP:
                    return state == State.RUNNING
                            || state == State.FAILED
                            || state == State.BLOCKED;
                case DELETE:
                    return state == State.STOPPED || state == State.UNREADABLE;
                default:
                    throw new AssertionError();
            }
        }
    }

    /**
     * One-use approval token. Neither the parsed profile nor its source text leaves this session.
     */
    public static final class Review {
        public final int number;
        public final int peers;
        public final int routes;

        private Review(int number, TunnelProfile profile) {
            this.number = number;
            peers = profile.peers.size();
            routes = profile.routing.prefixes.size();
        }
    }

    /** Only the controller's state machine runs. No socket, VPN, route or resolver is created. */
    private static final class Simulation implements TunnelBackend {
        @Override
        public void capture(TunnelPolicy.Capture plan) {}

        @Override
        public void start(TunnelPolicy.Attempt attempt, TunnelProfile profile, Events events) {
            events.online(attempt);
        }

        @Override
        public void stop(TunnelPolicy.Attempt attempt) {}
    }

    private static final TunnelPolicy.Prefix[] TEST_ENDPOINTS = {
        new TunnelPolicy.Prefix("192.0.2.0/24"),
        new TunnelPolicy.Prefix("198.51.100.0/24"),
        new TunnelPolicy.Prefix("203.0.113.0/24"),
        new TunnelPolicy.Prefix("2001:db8::/32"),
        new TunnelPolicy.Prefix("10.0.2.2/32")
    };

    private final Vault vault;
    private final TunnelController controller;
    private final boolean simulated;
    private final Map<Integer, Row> rows = new TreeMap<>();
    private Review pending;
    private String source;

    public ManagerSession(Vault vault) throws StoreException {
        this(vault, null);
    }

    public ManagerSession(Vault vault, TunnelController live) throws StoreException {
        simulated = live == null;
        controller = simulated ? new TunnelController(new Simulation()) : live;
        this.vault = vault;
        for (String id : vault.ids()) {
            if (!id.matches("lab-([1-9]|[12][0-9]|3[0-2])")) {
                throw new StoreException(StoreException.Reason.FAILED);
            }
            load(Integer.parseInt(id.substring(4)));
        }
    }

    private static String id(int number) {
        return "lab-" + number;
    }

    private void load(int number) {
        try {
            TunnelProfile profile = vault.load(id(number));
            add(profile);
            int routes = profile.routing.prefixes.size();
            rows.put(number, new Row(number, State.STOPPED, 0, profile.peers.size(), routes));
            return;
        } catch (StoreException failure) {
            if (failure.reason == StoreException.Reason.MISSING) return;
            if (failure.reason != StoreException.Reason.UNREADABLE) {
                // Never reuse a slot whose contents could not be determined.
                rows.put(number, new Row(number, State.UNAVAILABLE, 0, 0, 0));
                return;
            }
        } catch (ProfileException invalid) {
            // An incompatible profile cannot be started.
        }
        rows.put(number, new Row(number, State.UNREADABLE, 0, 0, 0));
    }

    private void add(TunnelProfile profile) throws ProfileException {
        if (!simulated) {
            boolean v4 = false, v6 = false;
            for (TunnelProfile.Address address : profile.addresses) {
                boolean ipv4 = address.address.getAddress().length == 4;
                if (ipv4 ? v4 : v6)
                    throw new ProfileException(0, "Use one interface address per family");
                if (ipv4) v4 = true;
                else v6 = true;
            }
            for (TunnelPolicy.Prefix route : profile.routing.prefixes) {
                if (!(route.network.getAddress().length == 4 ? v4 : v6))
                    throw new ProfileException(0, "Missing interface address for route family");
            }
            if (profile.mtu != 0 && profile.mtu < 1280)
                throw new ProfileException(0, "Minimum MTU is 1280");
        } else {
            for (TunnelProfile.Peer peer : profile.peers) {
                boolean allowed = false;
                for (TunnelPolicy.Prefix range : TEST_ENDPOINTS) {
                    if (range.contains(peer.endpointAddress.getAddress())) allowed = true;
                }
                if (!allowed)
                    throw new ProfileException(0, "Use only documentation endpoints or 10.0.2.2");
            }
        }
        try {
            controller.add(profile);
        } catch (IllegalArgumentException duplicate) {
            throw new ProfileException(0, "A saved profile already uses this interface identity");
        }
    }

    public List<Row> rows() {
        return new ArrayList<>(rows.values());
    }

    /** Called only for a freshly loaded live session, before the UI can reuse any slot. */
    public void restore(Set<String> active) {
        if (simulated) return;
        for (Row row : rows()) {
            if (row.state != State.STOPPED || !active.contains(id(row.number))) continue;
            try {
                act(row, Action.START);
            } catch (StoreException | ProfileException ignored) {
                // An unavailable route or profile must not prevent restoring independent tunnels.
            }
        }
    }

    public Review pending() {
        return pending;
    }

    public Review validate(String text) throws ProfileException, StoreException {
        discard();
        for (Row row : rows.values()) {
            if (row.state == State.UNAVAILABLE)
                throw new StoreException(StoreException.Reason.FAILED);
            if (row.state == State.UNREADABLE) {
                throw new ProfileException(0, "Resolve unreadable profiles before importing");
            }
        }
        int number = 1;
        while (rows.containsKey(number)) number++;
        if (number > 32) throw new StoreException(StoreException.Reason.FULL);
        TunnelProfile profile = TunnelProfile.parse(id(number), text);
        // Stage a disabled entry to apply the controller's duplicate-identity check before saving.
        add(profile);
        pending = new Review(number, profile);
        source = text;
        return pending;
    }

    public void discard() {
        if (pending != null) controller.remove(id(pending.number));
        pending = null;
        source = null;
    }

    public boolean save(Review approval) throws StoreException, ProfileException {
        if (approval == null || approval != pending) return false;
        String id = id(approval.number);
        String text = source;
        pending = null;
        source = null;
        try {
            vault.save(id, text);
        } catch (StoreException | ProfileException failure) {
            // Directory sync can fail after publication. Reconcile only this slot.
            controller.remove(id);
            load(approval.number);
            throw failure;
        }
        rows.put(
                approval.number,
                new Row(approval.number, State.STOPPED, 0, approval.peers, approval.routes));
        return true;
    }

    public boolean act(Row row, Action action) throws StoreException, ProfileException {
        if (pending != null || row == null || rows.get(row.number) != row || !row.allows(action)) {
            return false;
        }
        String id = id(row.number);
        int run = row.run;
        try {
            switch (action) {
                case START:
                    controller.enable(id);
                    run++;
                    break;
                case RESTART:
                    if (row.state == State.FAILED) controller.retry(id);
                    else controller.restart(id);
                    run++;
                    break;
                case STOP:
                    controller.disable(id);
                    break;
                case DELETE:
                    if (row.state == State.STOPPED) controller.remove(id);
                    rows.remove(row.number);
                    try {
                        vault.remove(id);
                    } catch (StoreException failure) {
                        load(row.number);
                        throw failure;
                    }
                    return true;
            }
        } catch (IllegalArgumentException conflict) {
            throw new ProfileException(
                    0,
                    simulated
                            ? "Another simulation already reserves these routes, DNS or port"
                            : "Another tunnel reserves these routes, DNS or port");
        } catch (IllegalStateException failure) {
            update(row.number, run);
            throw new ProfileException(
                    0, "VPN change failed. Check permission and current reservations.");
        }
        update(row.number, run);
        return true;
    }

    private void update(int number, int run) {
        State state;
        switch (controller.status(id(number)).state) {
            case UP:
                state = State.RUNNING;
                break;
            case STOPPED:
                state = State.STOPPED;
                break;
            case BLOCKED:
                state = State.BLOCKED;
                break;
            default:
                state = State.FAILED;
        }
        Row previous = rows.get(number);
        rows.put(number, new Row(number, state, run, previous.peers, previous.routes));
    }

    public TunnelPolicy.Status status(Row row) {
        return controller.status(id(row.number));
    }
}
