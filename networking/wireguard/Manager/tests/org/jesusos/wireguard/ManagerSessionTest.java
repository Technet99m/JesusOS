package org.jesusos.wireguard;

import static org.jesusos.wireguard.Fixtures.check;
import static org.jesusos.wireguard.Fixtures.rejected;
import static org.jesusos.wireguard.ManagerSession.Action.DELETE;
import static org.jesusos.wireguard.ManagerSession.Action.RESTART;
import static org.jesusos.wireguard.ManagerSession.Action.START;
import static org.jesusos.wireguard.ManagerSession.Action.STOP;
import static org.jesusos.wireguard.ManagerSession.State.RUNNING;
import static org.jesusos.wireguard.ManagerSession.State.STOPPED;
import static org.jesusos.wireguard.ManagerSession.State.UNAVAILABLE;
import static org.jesusos.wireguard.ManagerSession.State.UNREADABLE;

import org.jesusos.wireguard.ManagerSession.Review;
import org.jesusos.wireguard.ManagerSession.Row;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Host tests for the same UI model and fake backend as the APK, using memory in place of disk. */
public final class ManagerSessionTest {
    private static final class Memory implements ManagerSession.Vault {
        final Map<String, TunnelProfile> data = new HashMap<>();
        int writes;
        boolean failBefore;
        boolean failAfter;
        String unavailable;
        String unreadable;

        @Override
        public List<String> ids() {
            return new ArrayList<>(data.keySet());
        }

        @Override
        public TunnelProfile load(String id) throws StoreException {
            if (id.equals(unavailable)) throw new StoreException(StoreException.Reason.FAILED);
            if (id.equals(unreadable)) throw new StoreException(StoreException.Reason.UNREADABLE);
            if (!data.containsKey(id)) throw new StoreException(StoreException.Reason.MISSING);
            return data.get(id);
        }

        @Override
        public void save(String id, String text) throws StoreException, ProfileException {
            writes++;
            if (failBefore) throw new StoreException(StoreException.Reason.FAILED);
            data.put(id, TunnelProfile.parse(id, text));
            if (failAfter) throw new StoreException(StoreException.Reason.FAILED);
        }

        @Override
        public void remove(String id) throws StoreException {
            if (failBefore) throw new StoreException(StoreException.Reason.FAILED);
            data.remove(id);
            if (failAfter) throw new StoreException(StoreException.Reason.FAILED);
        }
    }

    private static String fixture(int number) {
        return Fixtures.peerFile(new Fixtures.Keys(), new Fixtures.Keys(), number, 51820);
    }

    private static void review() throws Exception {
        Memory vault = new Memory();
        ManagerSession model = new ManagerSession(vault);
        Review first = model.validate(fixture(1));
        check(first.number == 1 && first.peers == 1 && first.routes == 2);
        check(model.rows().isEmpty() && vault.writes == 0);
        model.discard();
        check(!model.save(first) && model.pending() == null);
        String text = fixture(2);
        Review second = model.validate(text);
        Review next = model.validate(text);
        check(!model.save(second) && model.pending() == next);
        check(!new ManagerSession(vault).save(next));
        check(!model.save(null) && vault.writes == 0);
        check(model.save(next) && !model.save(next));
        check(vault.writes == 1 && model.rows().get(0).state == STOPPED);
        rejected(ProfileException.class, () -> model.validate(text));
        check(model.pending() == null && vault.writes == 1);
        Review stale = model.validate(fixture(3));
        check(!model.act(model.rows().get(0), START));
        rejected(ProfileException.class, () -> model.validate("invalid"));
        check(!model.save(stale) && vault.writes == 1);
    }

    private static void validation() throws Exception {
        Memory vault = new Memory();
        ManagerSession model = new ManagerSession(vault);
        Fixtures.Keys client = new Fixtures.Keys();
        String text = Fixtures.peerFile(client, new Fixtures.Keys(), 1, 51820);
        ProfileException bad =
                rejected(
                        ProfileException.class,
                        () -> model.validate("[Interface]\nPostUp = " + client.secret));
        check(bad.line == 2 && !bad.getMessage().contains(client.secret) && bad.getCause() == null);
        rejected(ProfileException.class, () -> model.validate(text + "#" + "x".repeat(65536)));
        for (String endpoint :
                new String[] {
                    "192.0.2.5", "198.51.100.1", "203.0.113.2", "[2001:db8::1]", "10.0.2.2"
                }) {
            check(model.validate(text.replace("10.0.2.2", endpoint)).peers == 1);
            model.discard();
        }
        String peer = fixture(2);
        String mixed =
                text + peer.substring(peer.indexOf("[Peer]")).replace("10.0.2.2", "10.5.0.2");
        ProfileException invalid = rejected(ProfileException.class, () -> model.validate(mixed));
        check(!invalid.getMessage().contains("10.5.0.2"));
        check(!invalid.getMessage().contains(client.secret) && model.pending() == null);
        check(vault.writes == 0 && vault.data.isEmpty());
    }

    private static void independent() throws Exception {
        Memory vault = new Memory();
        ManagerSession model = new ManagerSession(vault);
        model.save(model.validate(fixture(1)));
        model.save(model.validate(fixture(2)));
        Row stoppedA = model.rows().get(0);
        check(!model.act(stoppedA, RESTART) && !model.act(stoppedA, STOP));
        check(model.act(stoppedA, START));
        check(model.act(model.rows().get(1), START));
        Row b = model.rows().get(1);
        check(b.state == RUNNING && b.run == 1);
        check(!model.act(stoppedA, DELETE));
        Row a = model.rows().get(0);
        check(a.state == RUNNING && a.run == 1 && !model.act(a, DELETE));
        check(model.act(a, RESTART) && !model.act(a, STOP));
        Row restarted = model.rows().get(0);
        check(restarted.state == RUNNING && restarted.run == 2);
        check(model.act(restarted, STOP));
        check(model.rows().get(0).state == STOPPED && model.rows().get(1) == b);
        check(model.rows().get(0).peers == 1 && model.rows().get(0).routes == 2);
        check(model.act(model.rows().get(0), DELETE));
        check(model.rows().size() == 1 && model.rows().get(0) == b);
        model.save(model.validate(fixture(3)));
        check(model.rows().get(0).number == 1 && !model.act(stoppedA, DELETE));
        check(model.rows().get(1) == b && b.state == RUNNING && b.run == 1);
        ManagerSession reopened = new ManagerSession(vault);
        check(reopened.rows().size() == 2 && !reopened.act(b, STOP));
        for (Row row : reopened.rows()) {
            check(row.state == STOPPED && row.run == 0 && row.peers == 1 && row.routes == 2);
        }
    }

    private static void conflict() throws Exception {
        ManagerSession model = new ManagerSession(new Memory());
        model.save(model.validate(fixture(1)));
        model.save(model.validate(fixture(1)));
        model.act(model.rows().get(0), START);
        Row running = model.rows().get(0);
        Row blocked = model.rows().get(1);
        ProfileException error = rejected(ProfileException.class, () -> model.act(blocked, START));
        check(!error.getMessage().contains("10.73.") && error.getCause() == null);
        check(model.rows().get(0) == running && model.rows().get(1).state == STOPPED);
        check(model.act(running, STOP) && model.act(blocked, START));
    }

    private static void reconcile() throws Exception {
        Memory vault = new Memory();
        ManagerSession model = new ManagerSession(vault);
        model.save(model.validate(fixture(1)));
        model.act(model.rows().get(0), START);
        Row a = model.rows().get(0);
        vault.failBefore = true;
        String b = fixture(2);
        Review rejected = model.validate(b);
        rejected(StoreException.class, () -> model.save(rejected));
        check(!model.save(rejected) && model.rows().size() == 1 && model.rows().get(0) == a);
        vault.failBefore = false;
        vault.failAfter = true;
        rejected(StoreException.class, () -> model.save(model.validate(b)));
        check(model.pending() == null && model.rows().size() == 2);
        check(model.rows().get(0) == a && model.rows().get(1).state == STOPPED);
        rejected(ProfileException.class, () -> model.validate(b));
        vault.failBefore = true;
        rejected(StoreException.class, () -> model.act(model.rows().get(1), DELETE));
        check(model.rows().size() == 2 && model.rows().get(1).state == STOPPED);
        vault.failBefore = false;
        rejected(StoreException.class, () -> model.act(model.rows().get(1), DELETE));
        check(model.rows().size() == 1 && model.rows().get(0) == a);
        check(a.state == RUNNING && a.run == 1);
    }

    private static void recovery() throws Exception {
        Memory vault = new Memory();
        vault.save("lab-1", fixture(1));
        vault.save("lab-2", fixture(2));
        vault.unavailable = "lab-1";
        ManagerSession blocked = new ManagerSession(vault);
        Row lost = blocked.rows().get(0);
        check(lost.state == UNAVAILABLE && !blocked.act(lost, DELETE));
        rejected(StoreException.class, () -> blocked.validate(fixture(3)));
        vault.unavailable = null;
        vault.unreadable = "lab-1";
        ManagerSession model = new ManagerSession(vault);
        check(model.rows().get(0).state == UNREADABLE && model.rows().get(0).peers == 0);
        check(!model.act(model.rows().get(0), START));
        check(model.act(model.rows().get(1), START));
        rejected(ProfileException.class, () -> model.validate(fixture(3)));
        check(model.act(model.rows().get(0), DELETE));
        check(vault.data.size() == 1 && model.rows().get(0).state == RUNNING);
        vault.save("unknown", fixture(3));
        rejected(StoreException.class, () -> new ManagerSession(vault));
    }

    private static void live() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.duringStart = () -> backend.events.online(backend.last);
        TunnelController controller = new TunnelController(backend);
        ManagerSession model = new ManagerSession(new Memory(), controller);
        rejected(
                ProfileException.class,
                () -> model.validate(fixture(1).replace(", fd73:1::2/128", "")));
        rejected(
                ProfileException.class,
                () -> model.validate(fixture(1).replace("/32,", "/32, 10.73.1.3/32,")));
        for (int n = 1; n <= 4; n++) {
            check(model.save(model.validate(fixture(n).replace("10.0.2.2", "10.8.0.1"))));
            check(model.act(model.rows().get(n - 1), START));
        }
        check(backend.devices.size() == 4);
        Row first = model.rows().get(0);
        backend.broken = "start";
        check(model.act(first, RESTART));
        Row failed = model.rows().get(0);
        check(failed.state == ManagerSession.State.FAILED && !failed.allows(DELETE));
        check(backend.devices.size() == 3 && backend.capture.reserved.size() == 4);
        backend.broken = null;
        check(model.act(failed, RESTART));
        backend.events.traffic(backend.last, 100, 200);
        Row recovered = model.rows().get(0);
        check(model.status(recovered).rxBytes == 200 && model.status(recovered).txBytes == 100);
        backend.broken = "capture";
        rejected(ProfileException.class, () -> model.act(recovered, STOP));
        Row blocked = model.rows().get(0);
        check(blocked.state == ManagerSession.State.BLOCKED && !blocked.allows(DELETE));
        backend.broken = null;
        check(model.act(blocked, STOP));
        check(backend.devices.size() == 3 && backend.capture.reserved.size() == 3);
    }

    private static void restore() throws Exception {
        Memory vault = new Memory();
        for (int i = 1; i <= 5; i++) vault.save("lab-" + i, fixture(i));
        vault.save("lab-6", fixture(2)); // Same routes as the second tunnel.
        vault.save("lab-7", fixture(7));
        vault.unreadable = "lab-1";
        vault.unavailable = "lab-3";
        Set<String> active = Set.of("lab-1", "lab-2", "lab-3", "lab-6", "lab-7", "lab-8");
        FakeBackend backend = new FakeBackend();
        backend.duringStart = () -> backend.events.online(backend.last);
        ManagerSession model = new ManagerSession(vault, new TunnelController(backend));
        model.restore(Set.of());
        check(backend.calls.isEmpty());
        model.restore(active);
        check(backend.devices.size() == 2);
        check(model.rows().get(0).state == UNREADABLE);
        check(model.rows().get(1).state == RUNNING);
        check(model.rows().get(2).state == UNAVAILABLE);
        check(model.rows().get(3).state == STOPPED && model.rows().get(4).state == STOPPED);
        check(model.rows().get(5).state == STOPPED && model.rows().get(6).state == RUNNING);
        model.restore(active);
        check(backend.devices.size() == 2 && model.rows().get(1).run == 1);
        ManagerSession offline = new ManagerSession(vault);
        offline.restore(active);
        check(offline.rows().get(1).state == STOPPED);
    }

    private static void capacity() throws Exception {
        Memory vault = new Memory();
        ManagerSession model = new ManagerSession(vault);
        for (int i = 1; i <= 32; i++) check(model.save(model.validate(fixture(i))));
        StoreException full = rejected(StoreException.class, () -> model.validate(fixture(33)));
        check(full.reason == StoreException.Reason.FULL && vault.writes == 32);
        check(new ManagerSession(vault).rows().size() == 32);
    }

    public static void main(String[] args) throws Exception {
        review();
        validation();
        independent();
        conflict();
        reconcile();
        recovery();
        capacity();
        live();
        restore();
        System.out.println(
                "ManagerSession passed: review, validation, independent, conflict, reconcile,"
                        + " recovery, capacity, live, restore");
    }
}
