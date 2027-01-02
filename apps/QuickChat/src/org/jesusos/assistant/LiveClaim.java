package org.jesusos.assistant;

/**
 * Whose turn it is to open the prompt. An invocation first looks at the app behind it, and the user
 * can have started something else by the time it is done. Only the latest one counts.
 */
final class LiveClaim {
    private int latest;

    /** Ends every earlier claim. */
    int take() {
        return ++latest;
    }

    boolean holds(int claim) {
        return claim == latest;
    }
}
