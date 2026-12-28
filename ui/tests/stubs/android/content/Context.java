/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.content;

import android.os.PowerManager;

public class Context {
    public static final int BIND_AUTO_CREATE = 1, BIND_NOT_FOREGROUND = 4;

    public Context getApplicationContext() {
        return this;
    }

    public <T> T getSystemService(Class<T> type) {
        return type.cast(new PowerManager());
    }

    public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
        throw new UnsupportedOperationException();
    }

    public void unbindService(ServiceConnection connection) {
        throw new UnsupportedOperationException();
    }
}
