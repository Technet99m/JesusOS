/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.os;

public final class PowerManager {
    public static boolean saver;

    public boolean isPowerSaveMode() {
        return saver;
    }
}
