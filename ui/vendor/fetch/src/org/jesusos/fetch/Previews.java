/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.SizeF;

/** Gives the widget picker previews of this phone, after it starts and after an update. */
public final class Previews extends BroadcastReceiver {
    private static final SizeF SIZE = new SizeF(328, 255);

    @Override
    public void onReceive(Context context, Intent intent) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        manager.setWidgetPreview(
                new ComponentName(context, InfoWidget.class),
                AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                InfoWidget.build(context, new InfoWidget.Values(context), SIZE));
        manager.setWidgetPreview(
                new ComponentName(context, MonitorWidget.class),
                AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                MonitorWidget.build(context, Sampler.example(), SIZE));
    }
}
