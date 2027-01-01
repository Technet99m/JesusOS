package android.os;

public final class SystemClock {
    public static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    public static long elapsedRealtime() {
        return System.nanoTime() / 1_000_000;
    }
}
