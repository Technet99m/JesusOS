package org.jesusos.assistant;

/** The account hint affects the sign-in offer only. It never authorizes a request. */
enum MobileStart {
    WAIT,
    OFFER,
    OPEN;

    static MobileStart decide(Boolean signedIn, boolean thread, boolean later, long elapsedMs) {
        if (thread || later || Boolean.TRUE.equals(signedIn)) return OPEN;
        if (Boolean.FALSE.equals(signedIn)) return OFFER;
        // Keep linked workspaces reachable even if this phone's service stays unavailable.
        return elapsedMs < 30_000 ? WAIT : OPEN;
    }
}
