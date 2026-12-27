package org.jesusos.assistant;

/**
 * The app a question was asked over and its verified draft field, if any. An answer can only be put
 * into that field, so every new question must say where it was asked.
 */
final class LiveReplySource {
    static final LiveReplySource NONE = new LiveReplySource("", "", null);

    final String name, label;

    /** A handle to an empty field or our own unchanged draft. Null otherwise. */
    final String field;

    LiveReplySource(String name, String label, String field) {
        this.name = name;
        this.label = label;
        this.field = field;
    }

    /** A new chat may use a fresh empty field, never the previous chat's occupied one. */
    LiveReplySource withoutReplacement(String inserted) {
        return field != null && field.equals(inserted)
                ? new LiveReplySource(name, label, null)
                : this;
    }

    /**
     * Where the answer to the question being sent belongs. {@code asked} is null for a reply typed
     * in the card, which stays with the first question. Anything else was asked somewhere new, even
     * in the same app: another chat looks the same from here. So without a field of its own the
     * answer has none, and never gets the previous one.
     */
    LiveReplySource next(LiveReplySource asked) {
        return asked == null ? this : asked;
    }
}
