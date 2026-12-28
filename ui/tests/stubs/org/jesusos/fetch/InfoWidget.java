/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.os.SystemClock;

final class InfoWidget {
    static int reads;

    static final class Values {
        Values(Context context) {
            reads++;
        }

        String signature() {
            return "" + SystemClock.elapsedRealtime();
        }
    }

    static void update(Context context, AppWidgetManager manager, int... ids) {}
}
