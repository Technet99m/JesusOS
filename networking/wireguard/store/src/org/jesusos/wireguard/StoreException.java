package org.jesusos.wireguard;

/** Storage failure safe to show or log. Carries fixed text only, never a cause or file content. */
public final class StoreException extends Exception {
    private static final long serialVersionUID = 1;

    public enum Reason {
        LOCKED("Unlock this Android user first"),
        FULL("Too many saved tunnels"),
        MISSING("Tunnel is not saved"),
        /** The key is gone, or the data is damaged or belongs to another ID. */
        UNREADABLE("Saved tunnel cannot be read"),
        /** Keystore or file system failure. A later attempt may succeed. */
        FAILED("Tunnel storage failed");

        private final String text;

        Reason(String text) {
            this.text = text;
        }
    }

    public final Reason reason;

    StoreException(Reason reason) {
        super(reason.text);
        this.reason = reason;
    }
}
