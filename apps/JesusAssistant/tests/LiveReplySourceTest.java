package org.jesusos.assistant;

public final class LiveReplySourceTest {
    private static final String APP = "org.example.chat";

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static LiveReplySource chat(String field) {
        return new LiveReplySource(APP, "Chat", field);
    }

    public static void main(String[] args) {
        LiveReplySource a = LiveReplySource.NONE.next(chat("field-a"));
        check("field-a".equals(a.field));
        // A gesture over the same draft may cross an expiry, unlink or New chat.
        LiveReplySource expired = a.withoutReplacement("field-a");
        check(expired.field == null && APP.equals(expired.name) && "Chat".equals(expired.label));
        check(a.withoutReplacement("another-field") == a);
        check(a.withoutReplacement(null) == a);
        check(expired.withoutReplacement("field-a") == expired);

        // "Make it shorter", typed in the card, still belongs to the first chat.
        check(a.next(null) == a);
        check(a.next(null).next(null) == a);

        // Another chat in the same app, whose field is in use or can't be read.
        LiveReplySource b = a.next(chat(null));
        check(b.field == null && APP.equals(b.name));
        // Nor does the first field come back with a reply typed in the card after that.
        check(b.next(null).field == null);

        // Another chat in the same app with an empty field.
        check("field-b".equals(a.next(chat("field-b")).field));
        check("field-b".equals(b.next(chat("field-b")).field));

        // An unknown app, and the camera, which has no app at all.
        check(a.next(new LiveReplySource("", "", null)).field == null);
        check(a.next(new LiveReplySource("org.example.mail", "Mail", null)).field == null);

        // A refused question goes back into the prompt with its own place, and is sent again.
        LiveReplySource refused = chat("field-b");
        check("field-b".equals(a.next(refused).next(refused).field));

        check(LiveReplySource.NONE.next(null).field == null);
        System.out.println("Live reply source checks passed");
    }
}
