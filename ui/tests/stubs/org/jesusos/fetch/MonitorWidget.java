/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.appwidget.AppWidgetManager;
import android.content.Context;

final class MonitorWidget {
    static int updates;
    static Sampler shown;

    static void update(Context context, AppWidgetManager manager, Sampler now, int... ids) {
        updates++;
        shown = now;
    }
}
