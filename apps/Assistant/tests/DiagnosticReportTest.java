package org.jesusos.assistant.fixture;

import java.time.Instant;

public final class DiagnosticReportTest {
    private static final String EVENT =
            "event=feedback_rejected code=E_FIXTURE_01 secret=seeded-secret";
    private static final String DEST = DiagnosticReport.RECIPIENT;

    private static DiagnosticReport report() {
        return new DiagnosticReport(EVENT, "fixture/emu64x", Instant.EPOCH, 100);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        DiagnosticReport r = report();
        check(!r.preview(true).contains("secret"));
        check(!r.preview(false).contains("emu64x"));
        check(r.preview(true).contains("fixture/emu64x"));
        check(r.approve(DEST, r.preview(true), true, 101));
        check(!r.approve(DEST, r.preview(true), true, 102));
        check(!report().approve("other", r.preview(false), false, 101));
        check(!report().approve(DEST, r.preview(false), true, 101));
        check(!report().approve(DEST, r.preview(false), false, 100 + DiagnosticReport.LIFETIME_MS));
        check(!report().approve(DEST, r.preview(false), false, 99));
        r = report();
        r.cancel();
        check(!r.approve(DEST, r.preview(false), false, 101));
        for (String bad : new String[] {null, "other app", EVENT + "\nprivate", EVENT.repeat(12)}) {
            try {
                new DiagnosticReport(bad, "", Instant.EPOCH, 1);
                throw new AssertionError("Unexpected event accepted");
            } catch (IllegalArgumentException expected) {
                // Unknown and unbounded events must not reach the preview.
            }
        }
    }
}
