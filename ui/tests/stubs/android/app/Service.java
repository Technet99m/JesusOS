/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

public abstract class Service extends Context {
    public abstract IBinder onBind(Intent intent);

    public void onRebind(Intent intent) {}

    public boolean onUnbind(Intent intent) {
        return false;
    }
}
