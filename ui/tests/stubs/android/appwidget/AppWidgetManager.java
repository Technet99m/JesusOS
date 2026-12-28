/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.appwidget;

import android.content.ComponentName;
import android.content.Context;

public final class AppWidgetManager {
    public static final int INVALID_APPWIDGET_ID = 0;

    public static AppWidgetManager getInstance(Context context) {
        return new AppWidgetManager();
    }

    /** Both kinds are always installed. */
    public int[] getAppWidgetIds(ComponentName provider) {
        return new int[] {1};
    }
}
