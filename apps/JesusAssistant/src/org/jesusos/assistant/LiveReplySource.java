package org.jesusos.assistant;

/**
 * The app a question was asked over and its verified draft field, if any. An answer can only be put
 * into that field, so every new question must say where it was asked.
 */
final class LiveReplySource {
    static final LiveReplySource NONE = new LiveReplySource("", "", null);
    // Phone Use accepts no more than this for one field.
    static final int MAX_DRAFT = 2000;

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

    // A permission change in either direction changes the disclosure on the card.
    static boolean sameDisclosure(boolean hasPicture, boolean shown, boolean current) {
        return !hasPicture || shown == current;
    }

    /** Keep only whole rows above the card. Omit the picture if less than a quarter is usable. */
    static int uncoveredHeight(int picture, int screen, int cardTop) {
        if (picture <= 0 || cardTop <= 0 || cardTop >= screen) return 0;
        int rows = (int) ((long) picture * cardTop / screen);
        return 4L * rows >= picture ? rows : 0;
    }

    String insertText(LiveReplyState reply) {
        return field == null ? null : finishedText(reply);
    }

    /** Copying a finished app reply needs no field handle and grants no editing rights. */
    String copyText(LiveReplyState reply, boolean stale) {
        return field != null && !stale ? null : finishedText(reply);
    }

    private String finishedText(LiveReplyState reply) {
        if (name.isEmpty()
                || reply.phase != LiveReplyState.Phase.DONE
                || reply.truncated
                || reply.stopRequested()
                || reply.reconnecting) return null;
        String text = LiveReplyText.draft(reply.answer());
        if (text.length() > MAX_DRAFT) return null;
        // Match the draft controller's input rules, including joiners in emoji and scripts.
        boolean visible = false;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\n' || c == '\t' || c == 0x200c || c == 0x200d) continue;
            switch (Character.getType(c)) {
                case Character.CONTROL:
                case Character.FORMAT:
                case Character.PRIVATE_USE:
                case Character.LINE_SEPARATOR:
                case Character.PARAGRAPH_SEPARATOR:
                case Character.SURROGATE:
                    return null;
                default:
                    visible |= !Character.isWhitespace(c) && !Character.isSpaceChar(c);
            }
        }
        return visible ? text : null;
    }
}
