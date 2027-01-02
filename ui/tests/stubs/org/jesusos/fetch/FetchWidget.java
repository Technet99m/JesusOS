/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.os.SystemClock;

final class FetchWidget {
    static int reads, updates;

    /** What the phone reports, or null for something new every time */
    static String steady;

    static final class Values {
        Values(Context context) {
            reads++;
        }

        String signature() {
            return steady != null ? steady : "" + SystemClock.elapsedRealtime();
        }
    }

    static void update(Context context, AppWidgetManager manager, Values values, int... ids) {
        updates++;
    }
}
