/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Builds one layout for each size the launcher shows, usually portrait and landscape. */
final class WidgetSizes {
    private WidgetSizes() {}

    static RemoteViews build(
            Context context, AppWidgetManager manager, int id, Function<SizeF, RemoteViews> each) {
        Bundle options = manager.getAppWidgetOptions(id);
        List<SizeF> sizes =
                options.getParcelableArrayList(
                        AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF.class);
        if (sizes == null || sizes.isEmpty()) {
            sizes = new ArrayList<>();
            sizes.add(fallback(context, manager, id, options));
        }
        int glass = brightWallpaper(context) ? R.drawable.glass_dense : R.drawable.glass;
        Map<SizeF, RemoteViews> views = new HashMap<>();
        // RemoteViews accepts up to 16 sizes.
        for (SizeF size : sizes) {
            if (views.size() == 16) break;
            RemoteViews sized = each.apply(size);
            sized.setInt(android.R.id.background, "setBackgroundResource", glass);
            views.put(size, sized);
        }
        return views.size() == 1 ? views.values().iterator().next() : new RemoteViews(views);
    }

    /** Muted text needs a denser background there. */
    static boolean brightWallpaper(Context context) {
        WallpaperColors colors =
                WallpaperManager.getInstance(context)
                        .getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
        return colors != null
                && (colors.getColorHints() & WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0;
    }

    private static SizeF fallback(
            Context context, AppWidgetManager manager, int id, Bundle options) {
        int width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
        int height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        if (width > 0 && height > 0) return new SizeF(width, height);
        AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
        float density = context.getResources().getDisplayMetrics().density;
        return info == null
                ? new SizeF(300, 200)
                : new SizeF(info.minWidth / density, info.minHeight / density);
    }
}
