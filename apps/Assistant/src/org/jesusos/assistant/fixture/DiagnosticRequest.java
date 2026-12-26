package org.jesusos.assistant.fixture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** One approved payload, bound to a request ID, a recipient and an elapsed-time deadline. */
final class DiagnosticRequest {
    final String id;
    final String recipient;
    final String payload;
    final long expires;
    final String digest;

    DiagnosticRequest(String id, String recipient, String payload, long expires) {
        this.id = id;
        this.recipient = recipient;
        this.payload = payload;
        this.expires = expires;
        digest = digest(id, recipient, payload, expires);
    }

    /** Checks the approval against what the screen shows at the moment of sending. */
    boolean current(String shownRecipient, String shownPayload, long now) {
        return now < expires && recipient.equals(shownRecipient) && payload.equals(shownPayload);
    }

    /** Per-screen state. Claim before IPC, including when there may never be a reply. */
    static final class Delivery {
        private boolean attempted;
        private String receipt;

        boolean attempted() {
            return attempted;
        }

        boolean claimPayload() {
            if (attempted) return false;
            attempted = true;
            return true;
        }

        String confirm(String message) {
            receipt = message;
            return message;
        }

        String unavailable() {
            return receipt == null
                    ? "Delivery is unconfirmed. You can check for a receipt without sending the report again."
                    : receipt + "\nThe latest receipt check was unsuccessful.";
        }
    }

    static String digest(String id, String recipient, String payload, long expires) {
        try {
            // Only the payload can contain a newline, so these fields cannot run together.
            byte[] hash =
                    MessageDigest.getInstance("SHA-256")
                            .digest(
                                    (id + '\n' + recipient + '\n' + expires + '\n' + payload)
                                            .getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) hex.append(String.format("%02x", b & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
