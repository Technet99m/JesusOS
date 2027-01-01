package android.os;

import java.util.Comparator;
import java.util.PriorityQueue;

/** One shared main thread, which follows the test's clock. */
public final class Handler {
    private static final class Work {
        final Runnable run;
        final long at, order;

        Work(Runnable run, long at, long order) {
            this.run = run;
            this.at = at;
            this.order = order;
        }
    }

    private static final PriorityQueue<Work> QUEUE =
            new PriorityQueue<>(
                    Comparator.<Work>comparingLong(w -> w.at).thenComparingLong(w -> w.order));
    private static long posted;

    static {
        Thread main = new Thread(Handler::loop, "main-looper");
        main.setDaemon(true);
        main.start();
    }

    public Handler(Looper looper) {}

    private static void loop() {
        try {
            while (true) {
                Work next = null;
                synchronized (QUEUE) {
                    if (!QUEUE.isEmpty() && QUEUE.peek().at <= SystemClock.elapsedRealtime())
                        next = QUEUE.poll();
                    else QUEUE.wait(2);
                }
                if (next != null) next.run.run();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean post(Runnable work) {
        return postDelayed(work, 0);
    }

    public boolean postDelayed(Runnable work, long millis) {
        synchronized (QUEUE) {
            QUEUE.add(new Work(work, SystemClock.elapsedRealtime() + millis, posted++));
            QUEUE.notifyAll();
        }
        return true;
    }
}
