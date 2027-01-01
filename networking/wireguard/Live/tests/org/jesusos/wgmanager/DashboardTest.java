package org.jesusos.wgmanager;

import java.util.HashMap;
import java.util.Map;

/** Names, sizes and rates from synthetic counters. */
public final class DashboardTest {
    private static void check(boolean test) {
        if (!test) throw new AssertionError();
    }

    private static void same(String expected, String actual) {
        if (!expected.equals(actual))
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    /** Triples of tunnel number, sent bytes and received bytes. */
    private static Map<Integer, Traffic.Sample> counters(long... values) {
        Map<Integer, Traffic.Sample> samples = new HashMap<>();
        for (int i = 0; i < values.length; i += 3)
            samples.put((int) values[i], new Traffic.Sample(0, values[i + 1], values[i + 2]));
        return samples;
    }

    private static void rates() {
        Traffic traffic = new Traffic();
        check(traffic.tx(Traffic.ALL) == Traffic.UNKNOWN && traffic.rx(7) == Traffic.UNKNOWN);
        traffic.add(5000, counters(1, 1000, 2000));
        // One sample has no rate, even if the counters are already high.
        check(traffic.tx(1) == Traffic.UNKNOWN && traffic.levels(1, 5)[20] == -1);
        traffic.add(6000, counters(1, 1500, 4000, 2, 900_000, 900_000));
        check(traffic.tx(1) == 500 && traffic.rx(1) == 2000);
        check(traffic.tx(2) == Traffic.UNKNOWN);
        check(traffic.tx(Traffic.ALL) == 500 && traffic.rx(Traffic.ALL) == 2000);
        traffic.add(8000, counters(1, 2500, 4000, 2, 900_200, 901_000));
        check(traffic.tx(1) == 500 && traffic.rx(1) == 0);
        check(traffic.tx(Traffic.ALL) == 600 && traffic.rx(Traffic.ALL) == 500);
        // A late sample covers both of its seconds.
        check(traffic.levels(1, 5)[19] == 1 && traffic.levels(1, 5)[20] == 1);
        // Stopped tunnels leave. A new run starts from unknown.
        traffic.add(9000, counters(2, 900_200, 901_000));
        check(traffic.tx(1) == Traffic.UNKNOWN && traffic.tx(2) == 0);
        check(traffic.levels(2, 5)[20] == 0);
        traffic.add(10000, counters(2, 0, 0));
        check(traffic.tx(2) == Traffic.UNKNOWN && traffic.tx(Traffic.ALL) == Traffic.UNKNOWN);
        traffic.add(11000, counters());
        check(traffic.tx(Traffic.ALL) == Traffic.UNKNOWN);
    }

    private static void gaps() {
        Traffic traffic = new Traffic();
        for (int i = 0; i <= 30; i++) traffic.add(i * 1000, counters(1, i * 50_000L, 0));
        for (int level : traffic.levels(1, 5)) check(level == 5);
        // Leaving the screen stops sampling. The bytes in between have no known second.
        traffic.add(35_000, counters(1, 9_000_000, 0));
        int[] levels = traffic.levels(1, 5);
        check(traffic.tx(1) == Traffic.UNKNOWN && levels[15] == 5);
        for (int i = 16; i < 21; i++) check(levels[i] == -1);
        traffic.add(36_000, counters(1, 9_100_000, 0));
        levels = traffic.levels(1, 5);
        // The scale follows the busiest second still shown.
        check(levels[20] == 5 && levels[19] == -1 && levels[14] == 3);
        traffic.add(9_000_000, counters(1, 9_100_000, 0));
        for (int level : traffic.levels(1, 5)) check(level == -1);
        // A clock that did not advance cannot give a rate.
        traffic.add(9_000_000, counters(1, 9_200_000, 0));
        check(traffic.tx(1) == Traffic.UNKNOWN);
    }

    private static void scale() {
        Traffic traffic = new Traffic();
        traffic.add(1000, counters(1, 0, 0));
        traffic.add(2000, counters(1, 148, 0));
        check(traffic.levels(1, 7)[20] == 1);
        traffic.add(3000, counters(1, 148, 4_000_000));
        check(traffic.levels(1, 7)[19] == 1 && traffic.levels(1, 7)[20] == 7);
        check(traffic.levels(9, 7).length == Traffic.COLUMNS && traffic.levels(9, 7)[20] == -1);
    }

    private static void text() {
        same("0 B", Labels.bytes(0));
        same("999 B", Labels.bytes(999));
        same("1.0 KB", Labels.bytes(1000));
        same("9.9 KB", Labels.bytes(9949));
        same("10 KB", Labels.bytes(9950));
        same("210 KB", Labels.bytes(210_000));
        same("1.0 MB", Labels.bytes(999_500));
        same("1.2 GB", Labels.bytes(1_200_000_000));
        same("9.2 EB", Labels.bytes(Long.MAX_VALUE));
        same("0s", Labels.age(-5));
        same("59s", Labels.age(59));
        same("1m", Labels.age(60));
        same("59m", Labels.age(3599));
        same("23h", Labels.age(86399));
        same("2d", Labels.age(2 * 86400));
        same("home", Labels.name("  home\n"));
        same("home lab", Labels.name("home \t\u00a0 lab"));
        same("a b", Labels.name("a\u202eb"));
        same("", Labels.name(" \u200b\n"));
        same("x".repeat(32), Labels.name("x".repeat(40)));
        // Never cut a character in half or end in a space.
        same("x".repeat(31), Labels.name("x".repeat(31) + "\ud83c\udfe0"));
        same("x".repeat(31), Labels.name("x".repeat(31) + " y"));
    }

    public static void main(String[] args) {
        rates();
        gaps();
        scale();
        text();
        System.out.println("Dashboard passed: rates, gaps, scale, text");
    }
}
