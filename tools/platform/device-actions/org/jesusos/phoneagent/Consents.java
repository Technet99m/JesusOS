package org.jesusos.phoneagent;

import android.content.Context;
import android.os.State;

import java.util.Map;

/** One made-up access, which only the test can grant. */
final class Consents {
    static Map<String, Consent> all(Context context) {
        return Map.of(
                "mailbox",
                new Consent(
                        "mailbox",
                        "Turn on Mailbox in Settings.",
                        () -> State.is("mailbox_granted"),
                        () -> State.put("mailbox_page", 1)));
    }
}
