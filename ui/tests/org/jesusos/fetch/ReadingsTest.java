/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** The widgets' numbers: counters, history and units. */
public final class ReadingsTest {
    public static void main(String[] args) {
        Locale.setDefault(Locale.US);
        cpu();
        memory();
        history();
        units();
        System.out.println("widget readings: ok");
    }

    private static void cpu() {
        String before =
                "cpu  100 0 100 700 100 0 0 0 50 0\n"
                        + "cpu0 50 0 50 350 50 0 0 0 25 0\n"
                        + "cpu1 50 0 50 350 50 0 0 0 25 0\n"
                        + "intr 1 2 3\n";
        // 100 more ticks in total: 30 busy, 60 idle, 10 waiting for storage. Guest time is in user.
        String after =
                "cpu  120 0 110 760 110 0 0 0 70 0\n"
                        + "cpu0 70 0 60 370 50 0 0 0 45 0\n"
                        + "cpu3 1 0 0 1 0 0 0 0 0 0\n";
        Map<Integer, long[]> first = ProcStat.ticks(before), second = ProcStat.ticks(after);
        ProcStat use = ProcStat.between(first, second);
        expect(30, Math.round(use.total * 100));
        expect(60, Math.round(use.cores.get(0) * 100));
        // One core went offline and one came online, so neither has two readings.
        expect(List.of(0), List.copyOf(use.cores.keySet()));

        expect(null, ProcStat.between(first, first));
        expect(null, ProcStat.between(Map.of(), second));
        expect(null, ProcStat.between(second, first));
        expect(0, ProcStat.ticks("").size());
        expect(0, ProcStat.ticks("cpu broken\ncpux 1 2 3 4\n").size());
        // Idle time can go back a little.
        ProcStat idle =
                ProcStat.between(
                        ProcStat.ticks("cpu 0 0 0 100 10\n"), ProcStat.ticks("cpu 0 0 0 120 9\n"));
        expect(0f, idle.total);

        expect(List.of("0.42", "0.38", "0.30"), ProcStat.load("0.42 0.38 0.30 1/900 4242\n"));
        expect(List.of(), ProcStat.load(""));
    }

    private static void memory() {
        String info =
                "MemTotal:        5939456 kB\nCached:  100 kB\nSwapCached:  7 kB\nBad: x kB\n";
        expect(5939456L * 1024, ProcStat.memory(info, "MemTotal"));
        expect(100L * 1024, ProcStat.memory(info, "Cached"));
        expect(-1L, ProcStat.memory(info, "MemAvailable"));
        expect(-1L, ProcStat.memory(info, "Bad"));
    }

    private static void history() {
        History past = new History(4);
        expect(true, Float.isNaN(past.last()));
        past.gap();
        expect("[NaN, NaN]", Arrays.toString(past.latest(2)));
        past.add(1);
        past.add(2);
        past.gap();
        past.gap();
        past.add(3);
        expect("[NaN, 1.0, 2.0, NaN, 3.0]", Arrays.toString(past.latest(5)));
        past.add(4);
        past.add(5);
        expect("[NaN, 3.0, 4.0, 5.0]", Arrays.toString(past.latest(4)));
        expect("[4.0, 5.0]", Arrays.toString(past.latest(2)));
        expect(5f, past.last());
        expect(5f, History.top(past.latest(4), 1));
        expect(9f, History.top(past.latest(4), 9));
    }

    private static void units() {
        expect("0 B", Units.size(-5));
        expect("999 B", Units.size(999));
        expect("1.0 KiB", Units.size(1024));
        expect("9.9 KiB", Units.size(10137));
        expect("10 KiB", Units.size(10220));
        expect("1.0 MiB", Units.size(1023 * 1024));
        expect("1.2 MiB/s", Units.rate(1.24e6f));
        expect("1.2M/s", Units.brief("1.2 MiB/s"));
        expect("12B/s", Units.brief("12 B/s"));
        expect("3.10 / 5.76 GiB", Units.of(3328599654L, 6184752906L, true));
        expect("3.1/5.8G", Units.of(3328599654L, 6184752906L, false));
        expect(54, Units.percent(3328599654L, 6184752906L));
        expect(0, Units.percent(5, 0));
        expect("6.12.18", Units.kernel("6.12.18-android16-5-g1234"));
        expect("6.12.18", Units.kernel("6.12.18"));
        expect("bb", Units.fit(3, "aaaa", "bb", "c"));
        expect("cc", Units.fit(1, "aaaa", "bbb", "cc"));
    }

    private static void expect(Object expected, Object actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
