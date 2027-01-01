package org.jesusos.phoneagent;

import android.os.SystemClock;
import java.util.Locale;

/**
 * The switch of one radio. It knows no network, device or address, so it cannot pair, scan or
 * configure anything. Android itself reconnects to what the owner already saved.
 */
abstract class Radio implements SystemControls.Control {
    enum State {
        OFF,
        TURNING_ON,
        ON,
        TURNING_OFF
    }

    // Android switches in the background. Most phones need one or two seconds. phone-mcp waits 8.
    private static final int WAIT_MS = 3000;
    private static final int POLL_MS = 100;

    /** Throws UnsupportedOperationException if the phone has no such radio. */
    abstract State state();

    /** Asks Android to switch. Returns an error code if Android refused, or null. */
    abstract String request(boolean on);

    @Override
    public final SystemControls.Reading read() {
        State state = state();
        // A radio counts as on only once Android says so.
        return new SystemControls.Reading(
                state == State.ON || state == State.TURNING_OFF ? 1 : 0,
                0,
                1,
                state.name().toLowerCase(Locale.ROOT),
                state == State.TURNING_ON || state == State.TURNING_OFF);
    }

    @Override
    public final String set(int on) {
        State wanted = on == 1 ? State.ON : State.OFF;
        if (state() == wanted) return null;
        String refused = request(on == 1);
        if (refused != null) return refused;
        for (int waited = 0; waited < WAIT_MS && state() != wanted; waited += POLL_MS)
            SystemClock.sleep(POLL_MS);
        return null;
    }
}
