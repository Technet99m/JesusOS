package org.jesusos.assistant;

public final class LiveReplyTextTest {
    private static void check(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }

    private static String shown(String markdown) {
        LiveReplyText text = LiveReplyText.of(markdown);
        StringBuilder out = new StringBuilder(text.text);
        for (LiveReplyText.Range r : text.ranges) {
            if (r.start < 0 || r.end <= r.start || r.end > text.text.length())
                throw new AssertionError(markdown);
            out.append('|').append(r.style).append(':').append(text.text, r.start, r.end);
        }
        return out.toString();
    }

    public static void main(String[] args) {
        check("", shown(""));
        check("One\n\nTwo\nThree", shown("One\r\n\r\n\r\nTwo\nThree\n"));
        check("Title\n• a b|HEADING:Title|BOLD:b", shown("## Title\n- a **b**"));
        check("• a\n  • b", shown("* a\n  * b"));
        check("run ls -l|CODE:ls -l", shown("run `ls -l`"));
        check("see docs|LINK:docs", shown("see [docs](https://example.org/x)"));
        check("a map|LINK:map", shown("a ![map](file:///secret)"));
        check("2 * 3 * 4 and *", shown("2 * 3 * 4 and \\*"));
        check("a[0] = b[1]", shown("a[0] = b[1]"));
        // Text that has only partly arrived.
        check("so bol|BOLD:bol", shown("so **bol"));
        check("run ls|CODE:ls", shown("run `ls"));
        check("  x = 1|CODE:  x = 1", shown("```py\n  x = 1"));
        for (String part = "# A **b *c* `d` [e](f)** \\* ![g]"; !part.isEmpty(); )
            shown(part = part.substring(0, part.length() - 1));

        check("Yes, ten works.", LiveReplyText.draft("Yes, **ten** works."));
        check(
                "Hi *Maya*",
                LiveReplyText.draft("Here you go:\n\n```text\nHi *Maya*\n```\nShorter?"));
        check("a\nb", LiveReplyText.draft("```\na\n```\n```\nb\n```"));
        check("Nothing", LiveReplyText.draft("```\n\n```\nNothing"));
        System.out.println("Live reply text checks passed");
    }
}
