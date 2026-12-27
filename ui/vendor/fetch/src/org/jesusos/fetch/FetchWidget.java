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
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.widget.RemoteViews;

/** A clock and a short system summary for the first home screen, in the spirit of fastfetch. */
public final class FetchWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        manager.updateAppWidget(ids, build(context));
    }

    static RemoteViews build(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.fetch);
        views.setTextViewText(R.id.os,
                context.getString(R.string.os_value, Build.VERSION.RELEASE_OR_CODENAME));
        views.setTextViewText(R.id.host, Build.MODEL);
        views.setTextViewText(R.id.kernel, kernel(System.getProperty("os.version", "")));
        views.setTextViewText(R.id.packages, String.valueOf(context.getPackageManager()
                .getInstalledPackages(PackageManager.PackageInfoFlags.of(0)).size()));

        StatFs data = new StatFs(Environment.getDataDirectory().getPath());
        long total = data.getTotalBytes();
        long used = total - data.getAvailableBytes();
        views.setTextViewText(R.id.disk, context.getString(R.string.disk_value,
                gibibytes(used), gibibytes(total)));

        // Counts from boot, so it ticks in the launcher without waking this app.
        views.setChronometer(R.id.uptime, 0, null, true);

        views.setOnClickPendingIntent(R.id.fetch, PendingIntent.getActivity(context, 0,
                new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE));
        views.setLightBackgroundLayoutId(R.layout.fetch_on_light);
        return views;
    }

    /** Drops the build suffix: 6.12.18-android16-5-g1234 becomes 6.12.18. */
    static String kernel(String release) {
        int dash = release.indexOf('-');
        return dash > 0 ? release.substring(0, dash) : release;
    }

    private static double gibibytes(long bytes) {
        return bytes / (double) (1L << 30);
    }
}
