package android.os;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class SystemClock {
    private static final TreeMap<Long, List<Runnable>> due = new TreeMap<>();
    private static long now = 1000;

    public static long elapsedRealtime() {
        return now;
    }

    static void later(Runnable work, long delay) {
        due.computeIfAbsent(now + delay, time -> new ArrayList<>()).add(work);
    }

    public static void advance(long time) {
        now += time;
        while (!due.isEmpty() && due.firstKey() <= now) {
            Map.Entry<Long, List<Runnable>> first = due.pollFirstEntry();
            for (Runnable work : first.getValue()) work.run();
        }
    }
}
