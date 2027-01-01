package android.os;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Handler {
    private static final ScheduledExecutorService MAIN =
            Executors.newSingleThreadScheduledExecutor(work -> new Thread(work, "main-looper"));

    public Handler(Looper looper) {}

    public boolean post(Runnable work) {
        return postDelayed(work, 0);
    }

    public boolean postDelayed(Runnable work, long millis) {
        MAIN.schedule(work, millis, TimeUnit.MILLISECONDS);
        return true;
    }
}
