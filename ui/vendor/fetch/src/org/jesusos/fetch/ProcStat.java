/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Reads the counters in /proc/stat and /proc/meminfo. Has no Android dependency. */
final class ProcStat {
    /** Total processor use since the previous reading, 0 to 1. */
    final float total;

    /** The same for each core that is online, by core number. */
    final Map<Integer, Float> cores;

    private ProcStat(float total, Map<Integer, Float> cores) {
        this.total = total;
        this.cores = cores;
    }

    /** Busy and total ticks since boot, by row. Row -1 is the sum of all cores. */
    static Map<Integer, long[]> ticks(String stat) {
        Map<Integer, long[]> rows = new TreeMap<>();
        for (String line : stat.split("\n")) {
            if (!line.startsWith("cpu")) continue;
            String[] fields = line.trim().split(" +");
            if (fields.length < 5) continue;
            long sum = 0;
            // Guest time, fields 9 and 10, is already part of user time.
            int end = Math.min(fields.length, 9);
            try {
                int row = fields[0].length() == 3 ? -1 : Integer.parseInt(fields[0].substring(3));
                for (int i = 1; i < end; i++) sum += Long.parseLong(fields[i]);
                long idle = Long.parseLong(fields[4]);
                if (end > 5) idle += Long.parseLong(fields[5]);
                rows.put(row, new long[] {sum - idle, sum});
            } catch (NumberFormatException damaged) {
                // Leave this row out.
            }
        }
        return rows;
    }

    /** Use between two readings, or null if no time has passed or a reading is missing. */
    static ProcStat between(Map<Integer, long[]> before, Map<Integer, long[]> after) {
        float total = use(before.get(-1), after.get(-1));
        if (Float.isNaN(total)) return null;
        Map<Integer, Float> cores = new TreeMap<>();
        for (Integer row : after.keySet()) {
            float use = use(before.get(row), after.get(row));
            if (row >= 0 && !Float.isNaN(use)) cores.put(row, use);
        }
        return new ProcStat(total, cores);
    }

    private static float use(long[] before, long[] after) {
        if (before == null || after == null || after[1] <= before[1]) return Float.NaN;
        // Idle time can run backwards by a tick.
        float use = (after[0] - before[0]) / (float) (after[1] - before[1]);
        return Math.max(0, Math.min(1, use));
    }

    /** One value of /proc/meminfo in bytes, or -1. */
    static long memory(String meminfo, String key) {
        for (String line : meminfo.split("\n")) {
            if (!line.startsWith(key + ":")) continue;
            String[] fields = line.substring(key.length() + 1).trim().split(" +");
            try {
                return Long.parseLong(fields[0]) * 1024;
            } catch (NumberFormatException damaged) {
                return -1;
            }
        }
        return -1;
    }

    /** The three load averages, or an empty list. */
    static List<String> load(String loadavg) {
        String[] fields = loadavg.trim().split(" +");
        List<String> load = new ArrayList<>();
        for (int i = 0; i < 3 && fields.length >= 3; i++) load.add(fields[i]);
        return load;
    }
}
