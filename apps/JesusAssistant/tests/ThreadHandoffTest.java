package org.jesusos.assistant;

import java.util.UUID;

public final class ThreadHandoffTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        String ticket = ThreadHandoff.ticket();
        check(!ticket.equals(ThreadHandoff.ticket()));
        check(ThreadHandoff.missed(ticket, false));
        check(!ThreadHandoff.missed(ticket, true));
        // Launcher, Share and connection settings intents never report a missing conversation.
        check(!ThreadHandoff.missed(null, false));
        check(!ThreadHandoff.missed("android.intent.action.MAIN", false));
        check(!ThreadHandoff.missed(UUID.randomUUID().toString(), false));
    }
}
