package org.jesusos.wgmanager;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Recent rates from real counter samples, one column per second. Kept in memory only. A second
 * nobody sampled stays unknown instead of becoming zero. Use from one thread.
 */
final class Traffic {
    static final int COLUMNS = 21;
    static final int ALL = 0;
    static final long UNKNOWN = -1;

    private static final int COLUMN_MS = 1000;
    private static final int LATE_MS = 2500;
    // Without a floor a lone keepalive would fill the graph.
    private static final long SMALLEST_PEAK = 10_000;

    /** Counter values at one sample, as reported by the running device. */
    static final class Sample {
        /** Unix seconds, or 0 before the first handshake. */
        final long handshake;

        final long tx, rx;

        Sample(long handshake, long tx, long rx) {
            this.handshake = handshake;
            this.tx = tx;
            this.rx = rx;
        }
    }

    private static final class Series {
        final long[] tx = new long[COLUMNS], rx = new long[COLUMNS];

        Series() {
            Arrays.fill(tx, UNKNOWN);
            Arrays.fill(rx, UNKNOWN);
        }

        void add(long nextTx, long nextRx, int columns) {
            for (int i = 0; i < Math.min(columns, COLUMNS); i++) {
                System.arraycopy(tx, 1, tx, 0, COLUMNS - 1);
                System.arraycopy(rx, 1, rx, 0, COLUMNS - 1);
                tx[COLUMNS - 1] = nextTx;
                rx[COLUMNS - 1] = nextRx;
            }
        }
    }

    private final Map<Integer, Series> history = new HashMap<>();
    private Map<Integer, Sample> previous = new HashMap<>();
    private long time;

    Traffic() {
        history.put(ALL, new Series());
    }

    /** Add the counters of every running tunnel by number, at a monotonic time. */
    void add(long now, Map<Integer, Sample> samples) {
        long elapsed = now - time;
        boolean continuous = !previous.isEmpty() && elapsed > 0 && elapsed <= LATE_MS;
        int columns =
                (int) Math.min(COLUMNS, Math.max(1, Math.round(elapsed / (double) COLUMN_MS)));
        Iterator<Integer> keys = history.keySet().iterator();
        while (keys.hasNext()) {
            int key = keys.next();
            if (key != ALL && !samples.containsKey(key)) keys.remove();
        }
        boolean known = false;
        long allTx = 0, allRx = 0;
        for (Map.Entry<Integer, Sample> entry : samples.entrySet()) {
            Sample before = previous.get(entry.getKey()), after = entry.getValue();
            Series series = history.computeIfAbsent(entry.getKey(), key -> new Series());
            // A lower counter belongs to a new run.
            if (!continuous || before == null || after.tx < before.tx || after.rx < before.rx) {
                series.add(UNKNOWN, UNKNOWN, columns);
                continue;
            }
            long tx = (after.tx - before.tx) * 1000 / elapsed;
            long rx = (after.rx - before.rx) * 1000 / elapsed;
            series.add(tx, rx, columns);
            allTx += tx;
            allRx += rx;
            known = true;
        }
        history.get(ALL).add(known ? allTx : UNKNOWN, known ? allRx : UNKNOWN, columns);
        previous = new HashMap<>(samples);
        time = now;
    }

    /** Latest sent bytes per second, or {@link #UNKNOWN}. */
    long tx(int key) {
        Series series = history.get(key);
        return series == null ? UNKNOWN : series.tx[COLUMNS - 1];
    }

    /** Latest received bytes per second, or {@link #UNKNOWN}. */
    long rx(int key) {
        Series series = history.get(key);
        return series == null ? UNKNOWN : series.rx[COLUMNS - 1];
    }

    /**
     * Filled squares per column, oldest first, scaled to the busiest second shown. Any traffic
     * fills at least one. Unknown seconds are {@link #UNKNOWN}.
     */
    int[] levels(int key, int rows) {
        int[] levels = new int[COLUMNS];
        Series series = history.get(key);
        if (series == null) {
            Arrays.fill(levels, (int) UNKNOWN);
            return levels;
        }
        long peak = SMALLEST_PEAK;
        for (int i = 0; i < COLUMNS; i++) peak = Math.max(peak, series.tx[i] + series.rx[i]);
        for (int i = 0; i < COLUMNS; i++) {
            long total = series.tx[i] + series.rx[i];
            if (series.tx[i] == UNKNOWN) levels[i] = (int) UNKNOWN;
            else if (total > 0)
                levels[i] = (int) Math.max(1, Math.round(total * (double) rows / peak));
        }
        return levels;
    }
}
