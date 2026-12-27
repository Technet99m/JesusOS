package org.jesusos.phoneagent;

public final class DraftSourcesTest {
    public static void main(String[] args) {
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
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
}
