/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.widget.RemoteViews;

/** The cross and a short system summary for the first home screen, in the spirit of fastfetch. */
public final class FetchWidget extends AppWidgetProvider {
    // Characters that fit beside the logo on a 360 dp phone.
    private static final int HOST = 13;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        manager.updateAppWidget(ids, build(context));
    }

    static RemoteViews build(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.fetch);
        views.setTextViewText(R.id.host, host(Build.MODEL, Build.DEVICE));
        views.setTextViewText(R.id.kernel, Units.kernel(System.getProperty("os.version", "")));

        // Counts from boot, so it ticks in the launcher without waking this app.
        views.setChronometer(R.id.uptime, 0, null, true);
        // Days and hours instead of 55:04:12. Older launchers only have the plain clock.
        if (Build.VERSION.SDK_INT >= 37)
            views.setBoolean(R.id.uptime, "setUseAdaptiveFormat", true);

        views.setOnClickPendingIntent(R.id.fetch, PendingIntent.getActivity(context, 0,
                new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE));
        return views;
    }

    /** The model name, or the shorter device name if the model would be cut off. */
    static String host(String model, String device) {
        return model.length() <= HOST ? model : device;
    }
}
