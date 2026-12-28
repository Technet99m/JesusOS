/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.content;

public class BroadcastReceiver {
    public static class PendingResult {
        public int finished;

        public void finish() {
            finished++;
        }
    }
}
