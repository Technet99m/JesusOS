/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.os;

public final class SystemClock {
    static long now = 1_000_000;

    public static long elapsedRealtime() {
        return now;
    }
}
