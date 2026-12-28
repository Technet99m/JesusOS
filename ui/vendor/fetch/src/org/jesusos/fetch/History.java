/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

/** The latest readings, oldest first. NaN marks a time without readings. No Android dependency. */
final class History {
    private final float[] values;
    private int next, size;

    History(int capacity) {
        values = new float[capacity];
    }

    void add(float value) {
        values[next] = value;
        next = (next + 1) % values.length;
        size = Math.min(size + 1, values.length);
    }

    /** Separates readings from before and after a pause, so the graph never joins them. */
    void gap() {
        if (size > 0 && !Float.isNaN(last())) add(Float.NaN);
    }

    float last() {
        return size == 0 ? Float.NaN : values[(next + values.length - 1) % values.length];
    }

    /** The latest {@code count} readings, padded with NaN at the start. */
    float[] latest(int count) {
        float[] latest = new float[count];
        for (int i = 0; i < count; i++) {
            int age = count - i;
            latest[i] =
                    age > size
                            ? Float.NaN
                            : values[(next - age + 2 * values.length) % values.length];
        }
        return latest;
    }

    /** The largest reading, but at least {@code floor}. */
    static float top(float[] values, float floor) {
        float top = floor;
        for (float value : values) if (value > top) top = value;
        return top;
    }
}
