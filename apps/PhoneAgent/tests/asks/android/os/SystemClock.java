package android.os;

/** Real time, and what a test adds to it. */
public final class SystemClock {
    private static long added;

    public static synchronized long elapsedRealtime() {
        return System.nanoTime() / 1_000_000 + added;
    }

    public static synchronized void advance(long millis) {
        added += millis;
    }
}
