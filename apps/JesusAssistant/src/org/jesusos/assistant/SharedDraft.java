package org.jesusos.assistant;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Untrusted shared text reduced to one bounded, quoted draft. Quoting every line means the draft
 * can never equal a command or imitate the source line.
 */
final class SharedDraft {
    static final int MAX_INPUT = 16_384;
    static final int MAX_EXCERPT = 2_000;
    static final int MAX_LINES = 40;
    static final int MAX_LINK = 1_024;
    static final long HANDOFF_MS = 10_000;
    static final String HEADER = "Shared text:";
    static final String SOURCE = "Source: ";
    static final String REMOVED = "[link removed]";
    private static final Pattern LINK =
            Pattern.compile("[a-z][a-z0-9+.-]{0,30}://[^\\s\"<>“”]*", Pattern.CASE_INSENSITIVE);

    // The confirmed draft crosses to the panel only in this process, on the main thread.
    private static String confirmed;
    private static long confirmedUntil;

    /** Exactly what the preview shows and the new thread receives. */
    final String text;

    final boolean shortened;
    final boolean linksChanged;

    private SharedDraft(String text, boolean shortened, boolean linksChanged) {
        this.text = text;
        this.shortened = shortened;
        this.linksChanged = linksChanged;
    }

    /** Returns null unless there is a visible excerpt. A link alone is not an excerpt. */
    static SharedDraft from(CharSequence input) {
        if (input == null || input.length() > MAX_INPUT) return null;
        String clean = clean(input.toString());
        boolean changed = false;
        String source = null;
        StringBuilder body = new StringBuilder();
        Matcher links = LINK.matcher(clean);
        int end = 0;
        while (links.find()) {
            String link = safeLink(links.group());
            changed |= !links.group().equalsIgnoreCase(link);
            body.append(clean, end, links.start());
            end = links.end();
            // Browsers append the page address after the selection.
            if (end == clean.length()
                    && (links.start() == 0
                            || Character.isWhitespace(clean.charAt(links.start() - 1)))) {
                source = link;
            } else {
                body.append(link == null ? REMOVED : link);
            }
        }
        String excerpt = body.append(clean.substring(end)).toString().trim();
        if (excerpt.codePoints().noneMatch(SharedDraft::visible)) return null;

        int limit = excerpt.length();
        if (limit > MAX_EXCERPT) {
            limit = MAX_EXCERPT;
            if (Character.isHighSurrogate(excerpt.charAt(limit - 1))) limit--;
        }
        int lines = 1;
        for (int i = 0; i < limit; i++) {
            if (excerpt.charAt(i) == '\n' && ++lines > MAX_LINES) limit = i;
        }
        boolean shortened = limit < excerpt.length();
        if (shortened) excerpt = excerpt.substring(0, limit).trim() + "…";
        String text = HEADER + "\n> " + excerpt.replace("\n", "\n> ");
        if (source != null) text += "\n\n" + SOURCE + source;
        return new SharedDraft(text, shortened, changed);
    }

    private static boolean visible(int c) {
        return c != ' '
                && c != '\n'
                && !joiner(c)
                && c != 0x3164
                && c != 0x115F
                && c != 0x1160
                && c != 0xFFA0
                && c != 0x2800;
    }

    private static boolean joiner(int c) {
        return c == 0x200C || c == 0x200D;
    }

    /** Remove invisible, bidirectional and control characters, then collapse blank space. */
    private static String clean(String text) {
        StringBuilder out = new StringBuilder();
        text.replace("\r\n", "\n")
                .codePoints()
                .forEach(
                        c -> {
                            int type = Character.getType(c);
                            if ((c >= '\n' && c <= '\r')
                                    || c == 0x85
                                    || type == Character.LINE_SEPARATOR
                                    || type == Character.PARAGRAPH_SEPARATOR) {
                                out.append('\n');
                            } else if (c == '\t' || type == Character.SPACE_SEPARATOR) {
                                out.append(' ');
                            } else if (joiner(c)
                                    || (type != Character.CONTROL
                                            && type != Character.FORMAT
                                            && type != Character.SURROGATE
                                            && type != Character.PRIVATE_USE
                                            && (c < 0xE0100 || c > 0xE01EF))) {
                                out.appendCodePoint(c);
                            }
                        });
        return out.toString()
                .replaceAll(" {2,}", " ")
                .replaceAll(" ?\n ?", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }

    /** An https address without credentials, query or fragment. Null if it isn't safe to keep. */
    private static String safeLink(String link) {
        try {
            URI uri = new URI(link);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || link.chars().anyMatch(c -> c > 0x7E)) return null;
            String safe =
                    "https://"
                            + uri.getHost().toLowerCase(Locale.ROOT)
                            + (uri.getPort() < 0 ? "" : ":" + uri.getPort())
                            + uri.getRawPath();
            return safe.length() > MAX_LINK ? null : safe;
        } catch (URISyntaxException invalid) {
            return null;
        }
    }

    static void confirm(SharedDraft draft, long now) {
        confirmed = draft.text;
        confirmedUntil = now + HANDOFF_MS;
    }

    /** Hands a confirmed draft over once. A late or repeated panel launch gets nothing. */
    static String take(long now) {
        String text = now < confirmedUntil ? confirmed : null;
        confirmed = null;
        return text;
    }
}
