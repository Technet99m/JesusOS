/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.os;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** One queue for all handlers. Its clock only moves in {@link #advance}. */
public class Handler {
    private record Task(long at, Runnable run) {}

    private static final List<Task> QUEUE = new ArrayList<>();

    public Handler(Looper looper) {}

    public boolean post(Runnable run) {
        return postDelayed(run, 0);
    }

    public boolean postDelayed(Runnable run, long ms) {
        return QUEUE.add(new Task(SystemClock.now + ms, run));
    }

    public void removeCallbacks(Runnable run) {
        QUEUE.removeIf(task -> task.run == run);
    }

    public static int waiting() {
        return QUEUE.size();
    }

    public static void advance(long ms) {
        long end = SystemClock.now + ms;
        while (true) {
            // The first of equals, so in the order they were posted
            Task next = QUEUE.stream().min(Comparator.comparingLong(Task::at)).orElse(null);
            if (next == null || next.at > end) break;
            QUEUE.remove(next);
            SystemClock.now = next.at;
            next.run.run();
        }
        SystemClock.now = end;
    }
}
