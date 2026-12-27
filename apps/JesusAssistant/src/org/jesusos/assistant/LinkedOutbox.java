package org.jesusos.assistant;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.UserManager;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * The one approved request the emulator's host may collect, and what the host reports back. Only
 * the consent screen may call {@link #submit}. Nothing here logs, or reads an intent.
 */
final class LinkedOutbox {
    static final int MAX_QUOTE = 4_096;
    static final int MAX_INSTRUCTION = 4_096;
    static final int MAX_REPLY = 16_384;

    // The host's runtime has full access, so only this synthetic text may be sent. Keep it the same
    // as approvedRequest() in tools/emulator/live-t3.ts.
    static final String LAB_QUOTE = "Riverstone";
    static final String LAB_INSTRUCTION = "follow up on this comment";
    static final String LAB_FOLLOW_UP = "What was the selected word?";

    // Has to fit in one shell argument, which Linux limits to 128 KiB.
    private static final int MAX_UPDATE = 98_304;

    static final String QUEUED = "queued";
    static final String CLAIMED = "claimed";
    static final String RUNNING = "running";
    static final String COMPLETED = "completed";
    static final String FAILED = "failed";
    // The host can't tell whether T3 Code ran the request, so it must not be sent again.
    static final String UNCONFIRMED = "unconfirmed";

    private static final Pattern THREAD = Pattern.compile("[\\x21-\\x7e]{1,256}");
    private static final Pattern LINK = Pattern.compile("t3-thread://[\\x21-\\x7e]{1,2048}");
    private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

    private static final String RECORD = "record";
    private static final String FOLLOW_UP = "followUp";

    private LinkedOutbox() {}

    /** Whether this is the userdebug product emulator, running as its unlocked system user. */
    static boolean available(Context context) {
        if (!"userdebug".equals(Build.TYPE) || !"lineage_sdk_phone_x86_64".equals(Build.PRODUCT)) {
            return false;
        }
        UserManager users = context.getSystemService(UserManager.class);
        return users != null && users.isSystemUser() && users.isUserUnlocked();
    }

    /** A copy of the latest request, or null. Changing it doesn't change the outbox. */
    static synchronized JSONObject latest(Context context) {
        return available(context) ? read(preferences(context)) : null;
    }

    /** Whether this is exactly one of the two requests the lab may send. */
    static boolean inScope(String quote, String instruction, boolean followUp) {
        return followUp
                ? quote.isEmpty() && LAB_FOLLOW_UP.equals(instruction)
                : LAB_QUOTE.equals(quote) && LAB_INSTRUCTION.equals(instruction);
    }

    /**
     * Queues text the user just approved. An empty threadId starts a thread. Otherwise it must name
     * the thread that just completed, which accepts one follow-up without a quote.
     */
    static synchronized boolean submit(
            Context context, UUID requestId, String quote, String instruction, String threadId) {
        if (!available(context)
                || threadId == null
                || !validText(quote, MAX_QUOTE)
                || !validText(instruction, MAX_INSTRUCTION)
                || !inScope(quote, instruction, !threadId.isEmpty())) {
            return false;
        }
        SharedPreferences preferences = preferences(context);
        JSONObject current = read(preferences);
        String state = current == null ? "" : current.optString("status");
        if (current != null && !COMPLETED.equals(state) && !FAILED.equals(state)) {
            return false;
        }

        boolean followUp = !threadId.isEmpty();
        if (followUp
                && (!quote.isEmpty()
                        || !COMPLETED.equals(state)
                        || !threadId.equals(current.optString("threadId"))
                        || preferences.getBoolean(FOLLOW_UP, false))) {
            return false;
        }
        try {
            JSONObject next =
                    new JSONObject()
                            .put("id", requestId.toString())
                            .put("quote", quote)
                            .put("instruction", instruction)
                            .put("threadId", threadId)
                            .put("link", followUp ? current.optString("link") : "")
                            .put("status", QUEUED)
                            .put("reply", "");
            return write(preferences, next, followUp);
        } catch (JSONException e) {
            return false;
        }
    }

    /** Hands the queued request to the host once. Returns encoded JSON, or null. */
    static synchronized String claim(Context context) {
        if (!available(context)) return null;
        SharedPreferences preferences = preferences(context);
        JSONObject current = read(preferences);
        if (current == null || !QUEUED.equals(current.optString("status"))) return null;
        try {
            JSONObject request = new JSONObject();
            for (String key : new String[] {"id", "quote", "instruction", "threadId"}) {
                request.put(key, current.getString(key));
            }
            String data =
                    Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(request.toString().getBytes(StandardCharsets.UTF_8));
            current.put("status", CLAIMED);
            // Save first. A lost response must not deliver the request twice.
            return write(preferences, current, preferences.getBoolean(FOLLOW_UP, false))
                    ? data
                    : null;
        } catch (JSONException e) {
            return null;
        }
    }

    /** Applies the host's next status for the claimed request. */
    static synchronized boolean update(Context context, String data) {
        if (!available(context)
                || data == null
                || data.length() > MAX_UPDATE
                || !BASE64URL.matcher(data).matches()) {
            return false;
        }
        SharedPreferences preferences = preferences(context);
        JSONObject current = read(preferences);
        if (current == null) return false;
        try {
            JSONObject update = decode(data);
            if (update.length() != 5) return false;
            String id = string(update, "id");
            String threadId = string(update, "threadId");
            String link = string(update, "link");
            String status = string(update, "status");
            String reply = string(update, "reply");
            if (!id.equals(current.getString("id"))
                    || !allowed(current.getString("status"), status)
                    || !(threadId.isEmpty() || THREAD.matcher(threadId).matches())
                    || !(link.isEmpty() || LINK.matcher(link).matches())
                    || !validText(reply, MAX_REPLY)) {
                return false;
            }
            // Without a thread, the request failed before one was created or its launch is unknown.
            if (threadId.isEmpty()
                    && (!(FAILED.equals(status) || UNCONFIRMED.equals(status))
                            || !link.isEmpty())) {
                return false;
            }
            String knownThread = current.getString("threadId");
            if (!knownThread.isEmpty() && !knownThread.equals(threadId)) return false;
            String knownLink = current.getString("link");
            if (!knownLink.isEmpty()) {
                if (!link.isEmpty() && !link.equals(knownLink)) return false;
                link = knownLink;
            }
            if (COMPLETED.equals(status) && !names(link, threadId)) return false;
            current.put("threadId", threadId)
                    .put("link", link)
                    .put("status", status)
                    .put("reply", reply);
            return write(preferences, current, preferences.getBoolean(FOLLOW_UP, false));
        } catch (JSONException | CharacterCodingException | IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean allowed(String from, String to) {
        boolean ended = FAILED.equals(to) || UNCONFIRMED.equals(to);
        if (CLAIMED.equals(from)) return ended || RUNNING.equals(to);
        return RUNNING.equals(from) && (ended || COMPLETED.equals(to));
    }

    /** Whether the link opens this thread. The host checks which environment it is in. */
    private static boolean names(String link, String threadId) {
        return link.matches("t3-thread://v2/[A-Za-z0-9_-]+/" + Pattern.quote(threadId));
    }

    private static JSONObject decode(String data) throws JSONException, CharacterCodingException {
        byte[] bytes = Base64.getUrlDecoder().decode(data);
        // Unlike new String(), a new decoder rejects malformed UTF-8.
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        JSONTokener tokens = new JSONTokener(json);
        Object value = tokens.nextValue();
        if (!(value instanceof JSONObject) || tokens.nextClean() != 0) {
            throw new JSONException("Expected one object");
        }
        return (JSONObject) value;
    }

    /** Unlike getString(), doesn't convert other types. */
    private static String string(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof String)) throw new JSONException("Expected a string");
        return (String) value;
    }

    /** Bounded text without control characters or broken surrogate pairs. May be empty. */
    private static boolean validText(String text, int max) {
        if (text == null || text.length() > max) return false;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) return false;
            if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') return false;
            i += Character.charCount(c);
        }
        return true;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("linked_outbox", Context.MODE_PRIVATE);
    }

    private static JSONObject read(SharedPreferences preferences) {
        String record = preferences.getString(RECORD, null);
        if (record == null) return null;
        try {
            return new JSONObject(record);
        } catch (JSONException e) {
            return null;
        }
    }

    private static boolean write(
            SharedPreferences preferences, JSONObject record, boolean followUp) {
        String oldRecord = preferences.getString(RECORD, null);
        boolean oldFollowUp = preferences.getBoolean(FOLLOW_UP, false);
        if (preferences
                .edit()
                .putString(RECORD, record.toString())
                .putBoolean(FOLLOW_UP, followUp)
                .commit()) {
            return true;
        }
        // A failed commit still changes the values in memory. Without this, the host could claim a
        // request the user was told wasn't sent.
        preferences.edit().putString(RECORD, oldRecord).putBoolean(FOLLOW_UP, oldFollowUp).commit();
        return false;
    }
}
