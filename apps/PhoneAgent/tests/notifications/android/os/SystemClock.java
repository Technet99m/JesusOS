package android.os;

public final class SystemClock {
    public static long elapsed;

    /** Time since the phone started. Setting its clock doesn't change it. */
    public static long elapsedRealtime() {
        return elapsed;
    }
}
