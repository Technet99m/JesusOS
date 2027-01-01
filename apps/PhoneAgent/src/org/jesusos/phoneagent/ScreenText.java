package org.jesusos.phoneagent;

import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the screen says, as far as it fits into an observation. Text that doesn't is read here once
 * for {@link AskFirst}. Only the topics it found stay, never the text, and they aren't part of the
 * observation. No Android code.
 */
final class ScreenText {
    private static final int MAX_FIELD = 300;
    private static final int MAX_TEXT = 20_000;

    private int left = MAX_TEXT;

    /** Whether anything is missing. */
    boolean truncated;

    /** What the missing parts are about. */
    final Set<String> topics = new LinkedHashSet<>();

    void put(JSONObject json, String key, String value) throws JSONException {
        put(json, key, value, false);
    }

    /** What is written in a field. Those are the user's own words, so they warn of nothing. */
    void written(JSONObject json, String value) throws JSONException {
        put(json, "text", value, true);
    }

    private void put(JSONObject json, String key, String value, boolean own) throws JSONException {
        String clean = Fields.clean(value).trim();
        int end = Math.min(clean.length(), Math.min(MAX_FIELD, left));
        if (end < clean.length()) {
            miss(own ? "" : clean);
            if (end > 0 && Character.isHighSurrogate(clean.charAt(end - 1))) end--;
        }
        if (end == 0) return;
        left -= end;
        json.put(key, clean.substring(0, end));
    }

    /** These aren't listed at all. */
    void miss(String... texts) {
        truncated = true;
        for (String text : texts) topics.addAll(AskFirst.topics(text));
    }
}
