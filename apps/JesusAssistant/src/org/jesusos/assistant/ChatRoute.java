package org.jesusos.assistant;

import java.util.regex.Pattern;

/** Only the local client can name a conversation. No hosts, credentials or query strings. */
final class ChatRoute {
    static final String CONNECTIONS = "settings/connections";
    private static final String ID = "[a-zA-Z0-9_-][a-zA-Z0-9_:-]{0,255}";
    private static final Pattern THREAD = Pattern.compile("(?!settings/|pair/)" + ID + "/" + ID);

    static String thread(String origin, String url) {
        if (url == null || !url.startsWith(origin)) return "";
        String path = url.substring(origin.length());
        return THREAD.matcher(path).matches() ? path : "";
    }

    /** A runtime handoff needs the resolved environment, never the local routing alias. */
    static boolean environment(String id) {
        return id != null
                && id.matches(ID)
                && !"local".equals(id)
                && !"settings".equals(id)
                && !"pair".equals(id);
    }

    static String handoff(String environmentId, String threadId) {
        if (!environment(environmentId) || threadId == null || !threadId.matches(ID)) return "";
        return environmentId + "/" + threadId;
    }

    /**
     * The client's read-only page for a thread that a linked machine owns, as the phone's own
     * server sees it.
     */
    static String linked(String phone, String environment, String thread) {
        String target = thread("", environment + "/" + thread);
        if (target.isEmpty() || thread("", phone + "/" + thread).isEmpty()) return "";
        return "linked/" + phone + "/" + target;
    }

    private ChatRoute() {}
}
