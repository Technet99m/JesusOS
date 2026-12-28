/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.net.TrafficStats;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Current readings and their recent past. Only used on the worker thread of {@link Live}. */
final class Sampler {
    // Readings further apart than this are not one line in a graph.
    private static final long GAP_MS = 25_000;
    private static final int CAPACITY = 256;

    final History cpuPast = new History(CAPACITY);
    final History rxPast = new History(CAPACITY);
    final History txPast = new History(CAPACITY);

    /** Null if this build doesn't allow reading it, or until the second reading. */
    ProcStat cpu;

    boolean cpuAllowed = true, netKnown = true;
    List<String> load = Collections.emptyList();
    long memTotal = -1, memFree = -1, memCache = -1, swapTotal = -1, swapFree = -1;

    /** Bytes per second, or NaN if unknown. */
    float rx = Float.NaN, tx = Float.NaN;

    private Map<Integer, long[]> ticks = Collections.emptyMap();
    private long rxBytes = TrafficStats.UNSUPPORTED, txBytes = TrafficStats.UNSUPPORTED;
    private long at;

    /**
     * Call when nobody looks any more. The next reading then only starts a new line in the graphs.
     */
    void pause() {
        at = 0;
    }

    void read() {
        long now = SystemClock.elapsedRealtime();
        boolean joined = at > 0 && now - at < GAP_MS;
        if (!joined) {
            cpuPast.gap();
            rxPast.gap();
            txPast.gap();
        }

        String stat = file("/proc/stat");
        cpuAllowed = stat != null;
        Map<Integer, long[]> counted = stat == null ? Collections.emptyMap() : ProcStat.ticks(stat);
        cpu = joined ? ProcStat.between(ticks, counted) : null;
        ticks = counted;
        if (cpu != null) cpuPast.add(cpu.total);
        String average = file("/proc/loadavg");
        load = average == null ? Collections.emptyList() : ProcStat.load(average);

        readMemory();

        long received = TrafficStats.getTotalRxBytes(), sent = TrafficStats.getTotalTxBytes();
        float seconds = (now - at) / 1000f;
        rx = joined ? rate(rxBytes, received, seconds) : Float.NaN;
        tx = joined ? rate(txBytes, sent, seconds) : Float.NaN;
        rxBytes = received;
        txBytes = sent;
        netKnown = received >= 0 && sent >= 0;
        if (joined) {
            rxPast.add(rx);
            txPast.add(tx);
        }
        at = now;
    }

    /**
     * Made-up readings for the widget picker, where there is no past to show. Never on a widget.
     */
    static Sampler example() {
        Sampler example = new Sampler();
        example.readMemory();
        for (int i = 0; i < CAPACITY; i++) {
            double wave = Math.sin(i / 9.0) + Math.sin(i / 3.7) * .6 + Math.sin(i * 1.9) * .3;
            example.cpuPast.add((float) (.34 + .15 * wave));
            boolean busy = i % 31 < 12;
            example.rxPast.add((float) ((busy ? 6e5 : 2e4) * (1 + Math.sin(i * 2.3) * .6)));
            example.txPast.add((float) ((busy ? 9e4 : 6e3) * (1 + Math.sin(i * 1.7) * .6)));
        }
        String before = "cpu 0 0 0 0\n", after = "cpu 24 0 0 76\n";
        int[] use = {31, 12, 46, 8, 22, 5, 17, 3};
        for (int i = 0; i < use.length; i++) {
            before += "cpu" + i + " 0 0 0 0\n";
            after += "cpu" + i + " " + use[i] + " 0 0 " + (100 - use[i]) + "\n";
        }
        example.cpu = ProcStat.between(ProcStat.ticks(before), ProcStat.ticks(after));
        example.rx = example.rxPast.last();
        example.tx = example.txPast.last();
        return example;
    }

    void readMemory() {
        String memory = file("/proc/meminfo");
        if (memory == null) memory = "";
        memTotal = ProcStat.memory(memory, "MemTotal");
        memFree = ProcStat.memory(memory, "MemAvailable");
        memCache = ProcStat.memory(memory, "Cached");
        swapTotal = ProcStat.memory(memory, "SwapTotal");
        swapFree = ProcStat.memory(memory, "SwapFree");
    }

    // A counter can restart when an interface goes away.
    private static float rate(long before, long after, float seconds) {
        return before < 0 || after < before || seconds <= 0
                ? Float.NaN
                : (after - before) / seconds;
    }

    private static String file(String path) {
        try {
            return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
        } catch (Exception denied) {
            return null;
        }
    }
}
