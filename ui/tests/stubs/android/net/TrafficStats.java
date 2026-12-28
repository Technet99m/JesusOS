/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.net;

import android.os.SystemClock;

/** Receives 1 byte and sends 2 per millisecond. */
public final class TrafficStats {
    public static final int UNSUPPORTED = -1;
    public static int reads;

    public static long getTotalRxBytes() {
        reads++;
        return SystemClock.elapsedRealtime();
    }

    public static long getTotalTxBytes() {
        return 2 * SystemClock.elapsedRealtime();
    }
}
