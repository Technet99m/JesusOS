package org.jesusos.assistant.fixture.linked;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Only the text the user selected and a reduced link. Show both fields before sending. */
public final class Quote {
    public static final int MAX_TEXT = 4000;
    private static final int MAX_LINK = 2048;

    public final String text;
    /** Empty when the page supplied no link that is safe to share. */
    public final String permalink;

    public Quote(String selectedText, String link) {
        text = clean(selectedText, MAX_TEXT);
        permalink = sanitize(link);
    }

    /** Rejects empty or oversized text. Removes characters that could hide or reorder content. */
    static String clean(String raw, int max) {
        if (raw == null) {
            throw new IllegalArgumentException("Text is required");
        }
        StringBuilder out = new StringBuilder();
        raw.replace("\r\n", "\n")
                .codePoints()
                .forEach(
                        c -> {
                            if (c == '\r'
                                    || c == 0x0b
                                    || c == '\f'
                                    || c == 0x85
                                    || c == 0x2028
                                    || c == 0x2029) {
                                out.append('\n');
                            } else if (c >= 0xd800 && c <= 0xdfff) {
                                out.append('\ufffd');
                            } else if (c == 0x200c || c == 0x200d) {
                                if (joins(out)) {
                                    out.appendCodePoint(c);
                                }
                            } else if (c == '\n' || c == '\t' || !hidden(c)) {
                                out.appendCodePoint(c);
                            }
                        });
        String text = out.toString().trim();
        if (text.isEmpty() || text.length() > max) {
            throw new IllegalArgumentException("Text is empty or longer than " + max);
        }
        return text;
    }

    /** Emoji and some scripts need a joiner. After ASCII, spaces or a joiner it only hides data. */
    private static boolean joins(CharSequence before) {
        if (before.length() == 0) {
            return false;
        }
        int c = Character.codePointBefore(before, before.length());
        int type = Character.getType(c);
        return c > 0x7f
                && (Character.isLetter(c)
                        || type == Character.NON_SPACING_MARK
                        || type == Character.COMBINING_SPACING_MARK
                        || type == Character.OTHER_SYMBOL
                        || type == Character.MODIFIER_SYMBOL);
    }

    private static boolean hidden(int c) {
        return Character.isISOControl(c)
                || c == 0x061c
                || c == 0x200b
                || c == 0x200e
                || c == 0x200f
                || (c >= 0x202a && c <= 0x202e)
                || (c >= 0x2060 && c <= 0x206f)
                || c == 0xfeff
                || (c >= 0xe0000 && c <= 0xe007f)
                || (c & 0xfffe) == 0xfffe;
    }

    /**
     * Keeps the web origin and path. Of the rest, only a numeric comment ID survives, such as
     * "?id=42" or "#issuecomment-42". Credentials, tracking and other parameters are dropped.
     */
    static String sanitize(String raw) {
        if (raw == null || raw.length() > MAX_LINK) {
            return "";
        }
        try {
            URI uri = new URI(raw.trim());
            String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
            if (!(scheme.equals("https") || scheme.equals("http")) || uri.getHost() == null) {
                return "";
            }
            StringBuilder out = new StringBuilder(scheme).append("://");
            out.append(uri.getHost().toLowerCase(Locale.ROOT));
            if (uri.getPort() != -1) {
                out.append(':').append(uri.getPort());
            }
            out.append(uri.getRawPath());
            if (uri.getRawQuery() != null) {
                for (String part : uri.getRawQuery().split("&")) {
                    if (part.matches("(id|comment|comment_id)=[0-9]{1,20}")) {
                        out.append('?').append(part);
                        break;
                    }
                }
            }
            String fragment = uri.getRawFragment();
            if (fragment != null && fragment.matches("[A-Za-z_-]{1,32}[0-9]{1,20}")) {
                out.append('#').append(fragment);
            }
            String link = new URI(out.toString()).toASCIIString();
            return link.length() > MAX_LINK ? "" : link;
        } catch (URISyntaxException invalid) {
            return "";
        }
    }
}
