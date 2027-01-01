package android.os;

/** Runs posted work at once and delayed work when the test moves the clock. */
public class Handler {
    public Handler(Looper looper) {}

    public boolean post(Runnable work) {
        work.run();
        return true;
    }

    public boolean postDelayed(Runnable work, long delay) {
        SystemClock.later(work, delay);
        return true;
    }
}
