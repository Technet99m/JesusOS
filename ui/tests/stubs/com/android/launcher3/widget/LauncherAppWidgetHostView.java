/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.widget;

import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import android.view.ViewTreeObserver;

/** A widget on the home screen. Set {@link #onScreen} to move its page. */
public class LauncherAppWidgetHostView {
    public static final ViewTreeObserver WINDOW = new ViewTreeObserver();

    public boolean onScreen;
    private final Context context;
    private final int id;
    private final AppWidgetProviderInfo info = new AppWidgetProviderInfo();

    public LauncherAppWidgetHostView(Context context, int id, String provider) {
        this.context = context;
        this.id = id;
        info.provider = new ComponentName("org.jesusos.fetch", "org.jesusos.fetch." + provider);
    }

    public void onVisibilityAggregated(boolean isVisible) {
        LiveWidgets.onVisibilityChanged(this, isVisible);
    }

    public AppWidgetProviderInfo getAppWidgetInfo() {
        return info;
    }

    public int getAppWidgetId() {
        return id;
    }

    public Context getContext() {
        return context;
    }

    public ViewTreeObserver getViewTreeObserver() {
        return WINDOW;
    }

    public boolean getGlobalVisibleRect(Rect rect) {
        return onScreen;
    }
}
