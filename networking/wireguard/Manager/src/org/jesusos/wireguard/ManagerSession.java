package org.jesusos.wireguard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** One foreground simulation. Access serially, off the UI thread. Only approved imports survive. */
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

        private Row(int number, State state, int run) {
            this.number = number;
            this.state = state;
            this.run = run;
        }

        public boolean allows(Action action) {
            switch (action) {
                case START:
                    return state == State.STOPPED;
                case RESTART:
                case STOP:
                    return state == State.RUNNING;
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
    private final TunnelController controller = new TunnelController(new Simulation());
    private final Map<Integer, Row> rows = new TreeMap<>();
    private Review pending;
    private String source;

    public ManagerSession(Vault vault) throws StoreException {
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
            add(vault.load(id(number)));
            rows.put(number, new Row(number, State.STOPPED, 0));
            return;
        } catch (StoreException failure) {
            if (failure.reason == StoreException.Reason.MISSING) return;
            if (failure.reason != StoreException.Reason.UNREADABLE) {
                // Never reuse a slot whose contents could not be determined.
                rows.put(number, new Row(number, State.UNAVAILABLE, 0));
                return;
            }
        } catch (ProfileException invalid) {
            // An incompatible profile must not participate in a simulation.
        }
        rows.put(number, new Row(number, State.UNREADABLE, 0));
    }

    private void add(TunnelProfile profile) throws ProfileException {
        for (TunnelProfile.Peer peer : profile.peers) {
            boolean allowed = false;
            for (TunnelPolicy.Prefix range : TEST_ENDPOINTS) {
                if (range.contains(peer.endpointAddress.getAddress())) allowed = true;
            }
            if (!allowed)
                throw new ProfileException(0, "Use only documentation endpoints or 10.0.2.2");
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
        rows.put(approval.number, new Row(approval.number, State.STOPPED, 0));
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
                    controller.restart(id);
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
                    0, "Another simulation already reserves these routes, DNS or port");
        }
        State state =
                controller.status(id).state == TunnelPolicy.State.UP
                        ? State.RUNNING
                        : State.STOPPED;
        rows.put(row.number, new Row(row.number, state, run));
        return true;
    }
}
