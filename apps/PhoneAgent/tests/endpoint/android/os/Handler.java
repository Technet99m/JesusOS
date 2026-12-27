package android.os;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One shared main thread, in posting order. */
public final class Handler {
    private static final ScheduledThreadPoolExecutor MAIN =
            new ScheduledThreadPoolExecutor(
                    1,
                    work -> {
                        Thread thread = new Thread(work, "main-looper");
                        thread.setDaemon(true);
                        return thread;
                    });
    private final Map<Runnable, Future<?>> delayed = new ConcurrentHashMap<>();

    public Handler(Looper looper) {}

    public boolean post(Runnable work) {
        MAIN.execute(work);
        return true;
    }

    public boolean postDelayed(Runnable work, long millis) {
        delayed.put(work, MAIN.schedule(work, millis, TimeUnit.MILLISECONDS));
        return true;
    }

    public void removeCallbacks(Runnable work) {
        Future<?> scheduled = delayed.remove(work);
        if (scheduled != null) scheduled.cancel(false);
    }
}
