package android.os;

/** One main thread. */
public final class Looper {
    static final Looper MAIN = new Looper();

    public static Looper getMainLooper() {
        return MAIN;
    }

    public static Looper myLooper() {
        return Thread.currentThread().getName().equals("main-looper") ? MAIN : null;
    }
}
