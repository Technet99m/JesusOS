package org.jesusos.assistant.fixture;

import java.util.HashMap;
import java.util.Map;

/** The simulated development thread. It keeps a few receipts in memory until they expire. */
final class DiagnosticInbox {
    static final int CAPACITY = 16;
    private final Map<String, Receipt> receipts = new HashMap<>();

    static final class Receipt {
        final String digest;
        final String diagnosis;
        final boolean duplicate;
        private final long expires;

        private Receipt(String digest, String diagnosis, boolean duplicate, long expires) {
            this.digest = digest;
            this.diagnosis = diagnosis;
            this.duplicate = duplicate;
            this.expires = expires;
        }
    }

    /** A lost response can only be queried. A restarted inbox cannot recreate the report. */
    Receipt lookup(String id, String digest, long now) {
        receipts.values().removeIf(old -> old.expires <= now);
        Receipt known = receipts.get(id);
        return known != null && known.digest.equals(digest)
                ? new Receipt(digest, known.diagnosis, true, known.expires)
                : null;
    }

    /** Returns null for anything except an intact, unexpired request for this thread. */
    Receipt receive(
            String id, String recipient, String payload, long expires, String digest, long now) {
        receipts.values().removeIf(old -> old.expires <= now);
        if (id == null
                || !id.matches("[0-9a-f-]{36}")
                || !DiagnosticReport.RECIPIENT.equals(recipient)
                || !DiagnosticReport.allowed(payload)
                || expires <= now
                || expires - now > DiagnosticReport.LIFETIME_MS
                || !DiagnosticRequest.digest(id, recipient, payload, expires).equals(digest)) {
            return null;
        }
        if (receipts.containsKey(id)) return lookup(id, digest, now);
        // Never evict a live receipt, since that would let its request run twice.
        if (receipts.size() >= CAPACITY) return null;
        String diagnosis =
                "E_FIXTURE_01 is the deliberate form failure. Retry the form without triggering "
                        + "the fault. Build fingerprint "
                        + (payload.contains("\nBuild ") ? "included." : "not included.");
        Receipt receipt = new Receipt(digest, diagnosis, false, expires);
        receipts.put(id, receipt);
        return receipt;
    }
}
