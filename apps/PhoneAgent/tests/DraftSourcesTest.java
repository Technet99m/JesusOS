package org.jesusos.phoneagent;

public final class DraftSourcesTest {
    public static void main(String[] args) {
        secondGesture();
        DraftSources sources = new DraftSources();
        byte[] a = {1}, b = {2}, answer = {3};
        sources.add("original", a, 20);
        sources.add("newGesture", a, 30);
        check(!sources.matches("original", b, 31));
        check(!sources.matches("original", null, 31));
        check(!sources.matches("other", a, 31));
        check(sources.matches("original", a, 31));
        sources.advance("original", answer);
        check(sources.matches("original", answer, 32));
        check(!sources.matches("newGesture", answer, 33));
        check(!sources.matches("original", a, 34));
        check(!sources.valid("original", 20 + DraftSources.LIFETIME));
        check(sources.valid("newGesture", 20 + DraftSources.LIFETIME));
        sources.clear();
        check(!sources.valid("newGesture", 20 + DraftSources.LIFETIME));
        for (int i = 0; i < 5; i++) sources.add("turn" + i, a, 50);
        check(!sources.valid("turn0", 51));
        check(sources.matches("turn4", a, 51));

        // The first reply may stream for over five minutes. Replacing it on a later turn
        // must neither retain permission for the original empty field nor renew the clock.
        sources.clear();
        long started = 1_200_000;
        sources.add("conversation", a, started);
        check(sources.matches("conversation", a, started + 330_000));
        sources.advance("conversation", answer);
        check(!sources.matches("conversation", a, started + 362_000));
        check(sources.matches("conversation", answer, started + 362_000));
        byte[] shorter = {4};
        sources.advance("conversation", shorter);
        check(!sources.matches("conversation", answer, started + 362_001));
        check(sources.matches("conversation", shorter, started + 899_999));
        check(!sources.valid("conversation", started + 900_000));
    }

    private static void secondGesture() {
        DraftSources sources = new DraftSources();
        byte[] chatA = {1}, chatB = {2}, firstB = {3}, shorterB = {4}, editedB = {5};
        sources.add("first", chatA, 0);
        sources.add("second", chatB, 1);
        // Opening B does not redirect a delayed response from A, even in the same app.
        check(!sources.matches("first", chatB, 2));
        check(!sources.matches("second", chatA, 3));
        check(sources.matches("second", chatB, 4));
        sources.advance("second", firstB);
        check(!sources.matches("first", firstB, 5));
        check(!sources.matches("second", editedB, 6));
        check(sources.matches("second", firstB, 7));
        sources.advance("second", shorterB);
        check(!sources.matches("second", firstB, 8));
        check(sources.matches("second", shorterB, 9));
        check(sources.matches("first", chatA, 10));
        check(!sources.matches("second", chatA, 11));
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
}
