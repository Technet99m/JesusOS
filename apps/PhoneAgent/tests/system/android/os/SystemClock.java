package android.os;

public final class SystemClock {
    /** Runs while the caller waits, as Android's display service does. */
    public static Runnable meanwhile = () -> {};

    public static void sleep(long millis) {
        meanwhile.run();
    }
}
