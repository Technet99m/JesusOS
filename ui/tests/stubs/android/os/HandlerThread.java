/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.os;

public class HandlerThread {
    public HandlerThread(String name) {}

    public void start() {}

    public Looper getLooper() {
        return new Looper();
    }
}
