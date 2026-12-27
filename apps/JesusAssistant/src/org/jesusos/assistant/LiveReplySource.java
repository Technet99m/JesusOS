package org.jesusos.assistant;

/**
 * The app a question was asked over, and the empty text field that was in use there. An answer can
 * only be put into that field, so every new question must say where it was asked.
 */
final class LiveReplySource {
    static final LiveReplySource NONE = new LiveReplySource("", "", null);

    final String name, label;

    /** What {@link DraftPermit#remember} returned, or null if there was no empty field. */
    final String field;

    LiveReplySource(String name, String label, String field) {
        this.name = name;
        this.label = label;
        this.field = field;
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
