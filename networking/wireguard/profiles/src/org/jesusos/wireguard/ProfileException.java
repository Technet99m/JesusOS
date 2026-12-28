package org.jesusos.wireguard;

/** Import failure safe to show or log. Carries fixed text and a line number, never file content. */
public final class ProfileException extends Exception {
    private static final long serialVersionUID = 1;

    /** One-based line, or 0 when the problem is not on a particular line. */
    public final int line;

    ProfileException(int line, String reason) {
        super(line == 0 ? reason : reason + " at line " + line);
        this.line = line;
    }
}
