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
        check(r.approve(DEST, r.preview(true), true, 101) != null);
        check(r.approve(DEST, r.preview(true), true, 102) == null);
        check(report().approve("other", r.preview(false), false, 101) == null);
        check(report().approve(DEST, r.preview(false), true, 101) == null);
        check(
                report().approve(DEST, r.preview(false), false, 100 + DiagnosticReport.LIFETIME_MS)
                        == null);
        check(report().approve(DEST, r.preview(false), false, 99) == null);
        r = report();
        r.cancel();
        check(r.approve(DEST, r.preview(false), false, 101) == null);
        testDelivery();
        for (String bad : new String[] {null, "other app", EVENT + "\nprivate", EVENT.repeat(12)}) {
            try {
                new DiagnosticReport(bad, "", Instant.EPOCH, 1);
                throw new AssertionError("Unexpected event accepted");
            } catch (IllegalArgumentException expected) {
                // Unknown and unbounded events must not reach the preview.
            }
        }
    }

    private static DiagnosticInbox.Receipt receive(
            DiagnosticInbox inbox, DiagnosticRequest q, long now) {
        return inbox.receive(q.id, q.recipient, q.payload, q.expires, q.digest, now);
    }

    private static void testDelivery() {
        DiagnosticRequest.Delivery delivery = new DiagnosticRequest.Delivery();
        check(!delivery.attempted());
        check(delivery.claimPayload());
        // A failed Binder send may have reached the recipient. Never submit it twice.
        check(delivery.attempted() && !delivery.claimPayload());
        check(delivery.unavailable().contains("unconfirmed"));
        check(delivery.confirm("Received once").equals("Received once"));
        check(!delivery.claimPayload());
        check(delivery.unavailable().startsWith("Received once"));
        check(!delivery.unavailable().contains("unconfirmed"));
        DiagnosticReport r = report();
        String text = r.preview(true);
        DiagnosticRequest q = r.approve(DEST, text, true, 101);
        long end = 100 + DiagnosticReport.LIFETIME_MS;
        check(q.payload.equals(text) && q.recipient.equals(DEST) && q.expires == end);
        check(q.current(DEST, text, end - 1));
        check(!q.current(DEST, text, end));
        check(!q.current("other", text, 102));
        check(!q.current(DEST, r.preview(false), 102));

        // A repeat returns the original receipt. The deadline still applies to it.
        DiagnosticInbox inbox = new DiagnosticInbox();
        DiagnosticInbox.Receipt first = receive(inbox, q, 102);
        check(!first.duplicate && first.digest.equals(q.digest));
        check(first.diagnosis.contains("E_FIXTURE_01"));
        check(first.diagnosis.contains("fingerprint included"));
        DiagnosticInbox.Receipt again = receive(inbox, q, 103);
        check(again.duplicate && again.digest.equals(first.digest));
        check(again.diagnosis.equals(first.diagnosis));
        check(inbox.lookup(q.id, q.digest, end - 1).diagnosis.equals(first.diagnosis));
        check(inbox.lookup(q.id, "wrong", end - 1) == null);
        check(inbox.lookup("wrong", q.digest, end - 1) == null);
        check(inbox.lookup(q.id, q.digest, end) == null);
        check(receive(inbox, q, end) == null);
        // Lost process state leaves delivery uncertain. A lookup cannot add a new record.
        DiagnosticInbox replacement = new DiagnosticInbox();
        check(replacement.lookup(q.id, q.digest, 104) == null);
        check(replacement.lookup(q.id, q.digest, 105) == null);

        // The recipient checks content and destination without relying on the sender.
        inbox = new DiagnosticInbox();
        String other = r.preview(false);
        check(inbox.receive(q.id, DEST, other, end, q.digest, 102) == null);
        check(inbox.receive(q.id, "other", text, end, q.digest, 102) == null);
        check(inbox.receive(q.id, DEST, text, end - 1, q.digest, 102) == null);
        check(inbox.receive(null, DEST, text, end, q.digest, 102) == null);
        check(receive(inbox, new DiagnosticRequest(q.id, "other", text, end), 102) == null);
        for (String bad :
                new String[] {
                    text + "\nprivate", text + " secret=x", "x" + text, text + "\n", "", EVENT
                }) {
            check(receive(inbox, new DiagnosticRequest(q.id, DEST, bad, end), 102) == null);
        }
        check(receive(inbox, new DiagnosticRequest(q.id, DEST, text, end + 9), 102) == null);

        // Refused attempts leave no trace, and a used ID cannot carry other content.
        check(!receive(inbox, q, 102).duplicate);
        check(receive(inbox, new DiagnosticRequest(q.id, DEST, other, end), 103) == null);
        check(receive(inbox, q, 104).duplicate);

        // A full inbox refuses new requests until old receipts expire.
        for (int i = 1; i < DiagnosticInbox.CAPACITY; i++) {
            check(receive(inbox, report().approve(DEST, other, false, 101), 105) != null);
        }
        DiagnosticRequest extra = report().approve(DEST, other, false, 101);
        check(receive(inbox, extra, 106) == null);
        check(receive(inbox, q, 107).duplicate);
        DiagnosticRequest later = new DiagnosticRequest(extra.id, DEST, other, end + 50);
        check(!receive(inbox, later, end).duplicate);
    }
}
