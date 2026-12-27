package org.jesusos.assistant;

import java.util.UUID;

/**
 * Marks a ticket as a request for one named conversation, so a ticket that is no longer valid can
 * be reported. The mark grants nothing. Only the in-process ticket chooses a conversation.
 */
final class ThreadHandoff {
    private static final String PREFIX = "org.jesusos.assistant.thread.";

    static String ticket() {
        return PREFIX + UUID.randomUUID();
    }

    /**
     * Whether an unredeemed intent asked for a conversation. A restored screen or one reopened from
     * Recents gets its first intent again, which is not a new request.
     */
    static boolean missed(String action, boolean replayed) {
        return !replayed && action != null && action.startsWith(PREFIX);
    }

    private ThreadHandoff() {}
}
