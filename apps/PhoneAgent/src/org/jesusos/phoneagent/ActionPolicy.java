package org.jesusos.phoneagent;

import java.util.Set;

/**
 * Which actions run without a question. The user wants to be asked only for security, privacy,
 * account or app changes and for what cannot be undone. Anything that is not listed here asks. No
 * request, setting or action can change that.
 */
final class ActionPolicy {
    /** Reads what the user has allowed, opens something in front, or is easy to undo. */
    private static final Set<String> FREE =
            Set.of(
                    "consent.open",
                    "notifications.history",
                    "notifications.list",
                    "packages.info",
                    "packages.launch",
                    "packages.list",
                    "packages.settings",
                    "packages.stage",
                    "packages.status");

    /** The questions the user can get for an action. */
    static final Set<String> KINDS =
            Set.of(
                    AskFirst.MESSAGE,
                    AskFirst.APP,
                    AskFirst.ACCESS,
                    AskFirst.PAIR,
                    AskFirst.ACCOUNT,
                    AskFirst.BUY,
                    AskFirst.DELETE);

    private ActionPolicy() {}

    static boolean free(String action) {
        return FREE.contains(action);
    }
}
