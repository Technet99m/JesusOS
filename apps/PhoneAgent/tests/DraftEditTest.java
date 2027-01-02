package org.jesusos.phoneagent;

public final class DraftEditTest {
    public static void main(String[] args) {
        String text = "Hello 🌍\nСьогодні о 5?\n— M";
        int first = text.indexOf("С"), last = text.indexOf("?");
        DraftEdit range = DraftEdit.capture(text, last, first);
        check(range.selection && range.excerpt.equals("Сьогодні о 5"));
        check(range.matches(last, first) && !range.matches(first, last));
        check(!range.matches(first, first));
        check(range.replace(text, null) == null);
        check(range.replace(text.replace("5", "6"), "test") == null);
        check(range.replace(text, " ") == null && range.replace(text, "a\u0000b") == null);
        check(range.replace(text, "a".repeat(2000)) == null);
        String result = range.replace(text, "Завтра\nо 6");
        check(result.equals("Hello 🌍\nЗавтра\nо 6?\n— M"));
        DraftEdit applied = range.verified("Завтра\nо 6", result.length(), result.length());
        check(applied.replace(result, null).equals(text));
        check(applied.replace(result, "Soon").equals("Hello 🌍\nSoon?\n— M"));
        check(applied.replace(result.replace("6", "7"), null) == null);
        DraftEdit full = DraftEdit.capture(text, 3, 3);
        check(!full.selection && full.excerpt.equals(text));
        check(full.replace(text, "One 🐈").equals("One 🐈"));
        check(full.verified("One 🐈", 6, 6).replace("One 🐈", null).equals(text));
        check(DraftEdit.capture(text, 7, 8) == null && DraftEdit.capture(text, -1, -1) == null);
        check(DraftEdit.capture(text, 5, 6) == null);
        check(DraftEdit.capture("a".repeat(2001), 0, 1) == null);
        // Replace, then the user types the old words again. Undo on the line must change nothing.
        DraftEdit word = DraftEdit.capture("Test draft", 0, 10).verified("Updated draft", 13, 13);
        check(word.replace("Updated draft", null).equals("Test draft"));
        check(word.replace("Test draft", null) == null);
        DraftSources sources = new DraftSources();
        sources.add("draft", new byte[] {1}, 1);
        sources.setEdit("draft", range);
        check(!sources.matches("draft", new byte[] {2}, 2));
        sources.expire(1 + DraftSources.LIFETIME);
        check(sources.edit("draft") == null);
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
}
