package org.jesusos.phoneagent;

/**
 * The only mutable range of a nonempty draft. The source handle separately binds the entire editor,
 * text and recipient. Neither the prefix nor suffix is needed by the assistant.
 */
final class DraftEdit {
    final int anchor, caret, start;
    final boolean selection;
    final String excerpt;
    private final String undo;

    private DraftEdit(
            int anchor, int caret, int start, boolean selection, String excerpt, String undo) {
        this.anchor = anchor;
        this.caret = caret;
        this.start = start;
        this.selection = selection;
        this.excerpt = excerpt;
        this.undo = undo;
    }

    static DraftEdit capture(String text, int anchor, int caret) {
        int left = Math.min(anchor, caret), right = Math.max(anchor, caret);
        if (text.length() > 2000 || !Fields.input(text) || !Fields.range(text, left, right))
            return null;
        boolean selection = left != right;
        String excerpt = selection ? text.substring(left, right) : text;
        if (!Fields.visible(excerpt)) return null;
        return new DraftEdit(anchor, caret, selection ? left : 0, selection, excerpt, null);
    }

    boolean matches(int from, int to) {
        return anchor == from && caret == to;
    }

    /** A null replacement is Undo. Only the previous verified edit supplies its value. */
    String replace(String text, String replacement) {
        String next = replacement == null ? undo : replacement;
        int end = start + excerpt.length();
        if (next == null
                || !Fields.input(next)
                || !Fields.visible(next)
                || !Fields.range(text, start, end)
                || !text.startsWith(excerpt, start)
                || (!selection && end != text.length())
                || next.equals(excerpt)
                || text.length() - excerpt.length() + next.length() > 2000) return null;
        return text.substring(0, start) + next + text.substring(end);
    }

    DraftEdit verified(String replacement, int from, int to) {
        return new DraftEdit(from, to, start, selection, replacement, excerpt);
    }
}
