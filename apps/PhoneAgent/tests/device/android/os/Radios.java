package android.os;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Radios that switch in the background, after radio_polls reads of their state. */
public final class Radios {
    private static final Map<String, Change> pending = new ConcurrentHashMap<>();
    public static volatile int changes;

    private static final class Change {
        final int moving;
        final int end;
        int polls;

        Change(int moving, int end, int polls) {
            this.moving = moving;
            this.end = end;
            this.polls = polls;
        }
    }

    public static synchronized boolean change(String radio, int moving, int end) {
        if (State.is("radio_refuses")) return false;
        changes++;
        if (State.is("radio_ignores")) return true;
        pending.put(radio, new Change(moving, end, State.get("radio_polls")));
        State.put(radio, moving);
        return true;
    }

    public static synchronized int state(String radio) {
        Change change = pending.get(radio);
        int now = State.get(radio);
        if (change == null || now != change.moving || change.polls-- > 0) return now;
        pending.remove(radio);
        State.put(radio, change.end);
        return change.end;
    }

    /** The radio is done by the next read. */
    public static synchronized void finish(String radio) {
        pending.get(radio).polls = 0;
    }
}
