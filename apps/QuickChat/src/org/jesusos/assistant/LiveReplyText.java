package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the small part of Markdown that agents use in short answers into plain text and styled
 * ranges. Links and pictures are never loaded or opened from here. Anything unknown stays as
 * written.
 */
final class LiveReplyText {
    enum Style {
        BOLD,
        ITALIC,
        CODE,
        LINK,
        HEADING
    }

    static final class Range {
        final Style style;
        final int start;
        int end;

        /** Where a link leads, exactly as written. */
        String target = "";

        Range(Style style, int start, int end) {
            this.style = style;
            this.start = start;
            this.end = end;
        }
    }

    final String text;
    final List<Range> ranges = new ArrayList<>();

    private LiveReplyText(String markdown) {
        StringBuilder out = new StringBuilder();
        boolean code = false, gap = false;
        for (String line : markdown.replace("\r\n", "\n").split("\n", -1)) {
            String bare = line.trim();
            if (bare.startsWith("```")) {
                code = !code;
                continue;
            }
            if (bare.isEmpty() && !code) {
                gap = out.length() > 0;
                continue;
            }
            if (out.length() > 0) out.append(gap ? "\n\n" : "\n");
            gap = false;
            int start = out.length();
            if (code) {
                out.append(line);
                add(Style.CODE, start, out.length());
                continue;
            }
            int level = 0;
            while (level < bare.length() && level < 6 && bare.charAt(level) == '#') level++;
            if (level > 0 && level < bare.length() && bare.charAt(level) == ' ') {
                inline(bare.substring(level + 1).trim(), out);
                add(Style.HEADING, start, out.length());
            } else if (bare.length() > 2
                    && "-*+".indexOf(bare.charAt(0)) >= 0
                    && bare.charAt(1) == ' ') {
                int depth = Math.min(2, (line.length() - line.stripLeading().length()) / 2);
                out.append("  ".repeat(depth)).append("• ");
                inline(bare.substring(2).trim(), out);
            } else {
                inline(bare, out);
            }
        }
        text = out.toString();
    }

    static LiveReplyText of(String markdown) {
        return new LiveReplyText(markdown);
    }

    /**
     * The text to put into an app. If the answer has exactly one fenced block, that is what the
     * agent meant for the app, and the rest is talk around it.
     */
    static String draft(String markdown) {
        String[] parts = ("\n" + markdown.replace("\r\n", "\n")).split("\n[ \t]*```", -1);
        if (parts.length == 3) {
            int line = parts[1].indexOf('\n');
            String block = line < 0 ? "" : parts[1].substring(line + 1).trim();
            if (!block.isEmpty()) return block;
        }
        return of(markdown).text;
    }

    private void add(Style style, int start, int end) {
        if (end > start) ranges.add(new Range(style, start, end));
    }

    private void inline(String s, StringBuilder out) {
        int bold = -1, italic = -1;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && "\\`*_[]#".indexOf(s.charAt(i + 1)) >= 0) {
                out.append(s.charAt(i + 1));
                i += 2;
            } else if (c == '`') {
                int close = s.indexOf('`', i + 1);
                // While text is still arriving, the end may not be here yet.
                int end = close < 0 ? s.length() : close;
                int start = out.length();
                out.append(s, i + 1, end);
                add(Style.CODE, start, out.length());
                i = close < 0 ? end : end + 1;
            } else if (s.startsWith("**", i)) {
                if (bold < 0 && (i + 2 == s.length() || s.charAt(i + 2) != ' ')) {
                    bold = out.length();
                } else if (bold >= 0) {
                    add(Style.BOLD, bold, out.length());
                    bold = -1;
                } else {
                    out.append("**");
                }
                i += 2;
            } else if (c == '*' && italic >= 0) {
                add(Style.ITALIC, italic, out.length());
                italic = -1;
                i++;
            } else if (c == '*' && s.indexOf('*', i + 1) > i + 1 && s.charAt(i + 1) != ' ') {
                italic = out.length();
                i++;
            } else if (c == '[' || c == '!' && s.startsWith("![", i)) {
                int open = c == '!' ? i + 1 : i;
                int close = s.indexOf("](", open);
                int end = close < 0 ? -1 : s.indexOf(')', close);
                if (end < 0 || s.indexOf('[', open + 1) >= 0 && s.indexOf('[', open + 1) < close) {
                    out.append(c);
                    i++;
                    continue;
                }
                int start = out.length();
                out.append(s, open + 1, close);
                add(Style.LINK, start, out.length());
                if (out.length() > start)
                    ranges.get(ranges.size() - 1).target =
                            LiveBlocks.target(s.substring(close + 2, end));
                i = end + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        if (bold >= 0) add(Style.BOLD, bold, out.length());
        if (italic >= 0) add(Style.ITALIC, italic, out.length());
    }
}
