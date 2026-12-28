package android.os;

/** SuggestionSpan uses platform uptime to seed its hash. */
public final class SystemClock {
    public static long uptimeMillis() {
        return 1L;
    }
}
