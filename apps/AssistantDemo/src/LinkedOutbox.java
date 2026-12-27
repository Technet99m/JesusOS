package org.jesusos.assistant.demo;

import android.content.Context;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** In-process answers for the production panel. No provider, credentials or live thread links. */
final class LinkedOutbox {
    static final int MAX_INSTRUCTION = 4096;
    static final String LAB_QUOTE = "Riverstone";
    static final String LAB_INSTRUCTION = "follow up on this comment";
    static final String LAB_FOLLOW_UP = "What was the selected word?";
    static final String QUEUED = "queued", CLAIMED = "claimed", RUNNING = "running";
    static final String COMPLETED = "completed", FAILED = "failed", UNCONFIRMED = "unconfirmed";
    private static final String THREAD = "demo-riverstone";
    private static JSONObject latest;

    private LinkedOutbox() {}

    static boolean available(Context context) {
        return true;
    }

    static JSONObject latest(Context context) {
        return latest;
    }

    // A recreated panel already has its last completed response in private storage.
    static void resume(JSONObject saved) {
        if (latest == null
                && saved != null
                && THREAD.equals(saved.optString("threadId"))
                && COMPLETED.equals(saved.optString("status"))) latest = saved;
    }

    static boolean inScope(String quote, String instruction, boolean followUp) {
        return followUp
                ? quote.isEmpty() && LAB_FOLLOW_UP.equals(instruction)
                : LAB_QUOTE.equals(quote) && LAB_INSTRUCTION.equals(instruction);
    }

    static boolean submit(
            Context context, UUID requestId, String quote, String instruction, String threadId) {
        boolean followUp = !threadId.isEmpty();
        if (!inScope(quote, instruction, followUp)) return false;
        if (followUp
                && (!THREAD.equals(threadId)
                        || latest == null
                        || !LAB_QUOTE.equals(latest.optString("quote")))) return false;
        try {
            latest =
                    new JSONObject()
                            .put("id", requestId.toString())
                            .put("quote", quote)
                            .put("instruction", instruction)
                            .put("threadId", THREAD)
                            .put("status", COMPLETED)
                            .put(
                                    "reply",
                                    followUp
                                            ? "The selected word was Riverstone."
                                            : "What inspired you to choose Riverstone?");
            return true;
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
