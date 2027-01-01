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
import android.os.Environment;
import android.provider.Settings;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;
import java.util.HashMap;
import java.util.Map;

/** The cross and a short system summary for the first home screen, in the spirit of fastfetch. */
public final class FetchWidget extends AppWidgetProvider {
    // The smallest widget each layout is for, and the width of its cross.
    private static final float[][] SIZES = {{280, 200, 72}, {320, 200, 80}, {360, 230, 106}};
    // The cross is 12 squares high and 8 wide, with gaps between them.
    private static final float TALL = 721f / 477;
    // Outer and card padding, and the gap after the cross
    private static final float AROUND = 16 + 32 + 18, ENDS = 16 + 36;
    private static final float NAME_SP = 18, TEXT_SP = 14, CHAR = .6f, LINE = 1.32f;
    private static final float KEY_LINES = 3, KEY_GAP = 3, ROW_GAP = 4;
    private static final int ROWS = 5;
    // Letters in a date like "Fri 31 Dec", and the smallest cross that still looks like one
    private static final int DATE = 10, LEAST = 40;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        update(context, manager, new Values(context), ids);
    }

    static void update(Context context, AppWidgetManager manager, Values values, int... ids) {
        manager.updateAppWidget(ids, build(context, values));
    }

    /** The launcher takes the largest layout that fits and changes it when the widget is resized. */
    static RemoteViews build(Context context, Values values) {
        Map<SizeF, RemoteViews> views = new HashMap<>();
        for (float[] size : SIZES)
            views.put(new SizeF(size[0], size[1]), build(context, values, size[0], size[1], size[2]));
        return new RemoteViews(views);
    }

    static RemoteViews build(
            Context context, Values values, float width, float height, float cross) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.fetch);
        float text = InfoWidget.sp(context, TEXT_SP), line = text * LINE;
        float room = width - AROUND - KEY_LINES * line - KEY_GAP;
        // With large text the cross makes way for the words.
        cross = Math.min(cross, room - DATE * text * CHAR);
        boolean shown = cross >= LEAST;
        views.setViewVisibility(R.id.cross, shown ? View.VISIBLE : View.GONE);
        if (shown) {
            views.setViewLayoutWidth(R.id.cross, cross, TypedValue.COMPLEX_UNIT_DIP);
            views.setViewLayoutHeight(R.id.cross, cross * TALL, TypedValue.COMPLEX_UNIT_DIP);
            room -= cross;
        }
        int letters = (int) (room / (text * CHAR));
        text(context, views, R.id.mem, R.string.memory, values.memory(letters));
        text(context, views, R.id.disk, R.string.disk, values.disk(letters));
        // Large text in a low widget: the other rows matter more.
        int rows =
                (int)
                        ((height - ENDS - InfoWidget.sp(context, NAME_SP) * LINE)
                                / (line + ROW_GAP));
        views.setViewVisibility(R.id.os_row, rows >= ROWS ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.disk_row, rows >= ROWS - 1 ? View.VISIBLE : View.GONE);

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

    private static void text(Context context, RemoteViews views, int id, int name, String value) {
        if (value == null) value = context.getString(R.string.unknown);
        views.setTextViewText(id, value);
        views.setContentDescription(id, context.getString(name) + ": " + value);
    }

    /** What can change, read once for all widgets. */
    static final class Values {
        private final Context context;
        private final long memUsed, mem, diskFree;

        Values(Context context) {
            this.context = context;
            Sampler memory = new Sampler();
            memory.readMemory();
            mem = memory.memTotal;
            memUsed = memory.memFree < 0 ? -1 : mem - memory.memFree;
            // Zero if it can't be read, and never on a phone that still runs
            diskFree = Environment.getDataDirectory().getUsableSpace();
        }

        /** Null if the phone doesn't tell. */
        String memory(int letters) {
            if (mem <= 0 || memUsed < 0) return null;
            return Units.fit(
                    letters, Units.of(memUsed, mem, true), Units.of(memUsed, mem, false));
        }

        String disk(int letters) {
            if (diskFree <= 0) return null;
            String size = Units.size(diskFree);
            return Units.fit(
                    letters,
                    context.getString(R.string.free, size),
                    context.getString(R.string.free, Units.brief(size)),
                    Units.brief(size));
        }

        /** Changes when the widget would look different. */
        String signature() {
            return memory(Integer.MAX_VALUE)
                    + disk(Integer.MAX_VALUE)
                    + context.getResources().getConfiguration().fontScale;
        }
    }
}
