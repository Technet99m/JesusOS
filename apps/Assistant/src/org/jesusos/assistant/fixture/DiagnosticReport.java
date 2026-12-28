package org.jesusos.assistant.fixture;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/** The diagnostic fixture accepts one known failure, never arbitrary logs or destinations. */
final class DiagnosticReport {
    static final String RECIPIENT = "Simulated render farm / JesusOS / Development";
    static final long LIFETIME_MS = 120_000;
    private static final String EVENT = "event=feedback_rejected code=E_FIXTURE_01";
    private static final String BUILD = "[a-zA-Z0-9_./+,:-]{1,256}";
    private static final String TITLE = "JesusOS Test Target\n";
    private static final String STEPS = "\nReproduce by triggering the form fault.\n" + EVENT;
    private static final Pattern PAYLOAD =
            Pattern.compile(
                    Pattern.quote(TITLE)
                            + "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}"
                            + "(\\.[0-9]{1,9})?Z"
                            + Pattern.quote(STEPS)
                            + "(\nBuild "
                            + BUILD
                            + ")?");
    private final String summary;
    private final String build;
    private final long opened;
    private boolean closed;

    DiagnosticReport(String event, String fingerprint, Instant observed, long elapsed) {
        if (event == null
                || event.length() > 512
                || !event.startsWith(EVENT + " secret=")
                || event.indexOf('\n') >= 0
                || event.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Unknown fixture event");
        }
        // Reconstruct from constants. Nothing supplied by the sending app is interpolated.
        summary = TITLE + observed + STEPS;
        build = fingerprint != null && fingerprint.matches(BUILD) ? "\nBuild " + fingerprint : "";
        opened = elapsed;
    }

    /** The recipient repeats this check instead of trusting the sender. */
    static boolean allowed(String payload) {
        return payload != null && payload.length() <= 512 && PAYLOAD.matcher(payload).matches();
    }

    String preview(boolean includeBuild) {
        return includeBuild ? summary + build : summary;
    }

    void cancel() {
        closed = true;
    }

    /** Allows one decision. Returns null unless the screen matches what will be delivered. */
    DiagnosticRequest approve(
            String recipient, String displayed, boolean includeBuild, long elapsed) {
        if (closed) return null;
        closed = true;
        if (elapsed < opened
                || elapsed - opened >= LIFETIME_MS
                || !RECIPIENT.equals(recipient)
                || !preview(includeBuild).equals(displayed)
                || !allowed(displayed)) {
            return null;
        }
        return new DiagnosticRequest(
                UUID.randomUUID().toString(), recipient, displayed, opened + LIFETIME_MS);
    }
}
