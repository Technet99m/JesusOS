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
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;
import java.util.Date;
import java.util.Locale;

/** The system at a glance, laid out like fastfetch. */
public final class InfoWidget extends AppWidgetProvider {
    // Row names in the order they appear, and the order in which they are given up for space.
    private static final int[][] ROWS = {
        {R.id.key_host, R.id.label_host, R.id.value_host, 5},
        {R.id.key_os, R.id.label_os, R.id.value_os, 0},
        {R.id.key_build, R.id.label_build, R.id.value_build, 7},
        {R.id.key_kernel, R.id.label_kernel, R.id.value_kernel, 4},
        {R.id.key_uptime, R.id.label_uptime, R.id.value_uptime, 1},
        {R.id.key_cpu, R.id.label_cpu, R.id.value_cpu, 8},
        {R.id.key_battery, R.id.label_battery, R.id.value_battery, 6},
        {R.id.key_disk, R.id.label_disk, R.id.value_disk, 3},
        {R.id.key_memory, R.id.label_memory, R.id.value_memory, 2},
    };
    private static final float PADDING = 24, RAIL_PADDING = 10, PALETTE = 11.5f;
    // Rail insets, icon, label gap and the space between rail and values.
    private static final float RAIL = 18, ICON_SP = 14, LABEL_GAP = 6, VALUE_GAP = 11;
    private static final int LABEL_CHARS = 7;
    private static final float ROW_SP = 20, TEXT_SP = 13, CHAR = .6f;
    // Below this many characters the names make way for the values.
    private static final int NARROW = 15;
    // "JesusOS" and "6.12.18" always fit.
    private static final int LEAST = 7;
    private static final int WARN = 90;
    private static final float TEXT_MIN_SP = 6;
    // With room to spare, rows and letters grow up to these sizes, while this many letters fit.
    private static final float ROW_MAX_SP = 26, TEXT_MAX_SP = 15.5f;
    private static final int ENOUGH = 23;
    private static final int[] DOTS = {
        R.id.dot_1, R.id.dot_2, R.id.dot_3, R.id.dot_4, R.id.dot_5, R.id.dot_6, R.id.dot_7
    };
    private static final float DOT = 20;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        update(context, manager, ids);
    }

    @Override
    public void onAppWidgetOptionsChanged(
            Context context, AppWidgetManager manager, int id, Bundle options) {
        update(context, manager, id);
    }

    static void update(Context context, AppWidgetManager manager, int... ids) {
        Values values = new Values(context);
        for (int id : ids)
            manager.updateAppWidget(
                    id,
                    WidgetSizes.build(context, manager, id, size -> build(context, values, size)));
    }

    static RemoteViews build(Context context, Values values, SizeF size) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.info);
        float row = sp(context, ROW_SP);
        float free = size.getHeight() - PADDING - RAIL_PADDING;
        int count = Math.min(ROWS.length, (int) ((free - PALETTE - row) / row));
        boolean palette = count >= 4;
        if (!palette) count = Math.max(1, (int) (free / row));

        float letter = sp(context, TEXT_SP) * CHAR;
        float wide = size.getWidth() - PADDING - RAIL - sp(context, ICON_SP) - VALUE_GAP;
        int room = (int) ((wide - LABEL_GAP - LABEL_CHARS * letter) / letter);
        boolean names = room >= NARROW;

        float height = ROW_SP, text = TEXT_SP;
        if (names && palette) {
            float high = ROW_SP * (free - PALETTE) / ((count + 1) * row);
            float broad = TEXT_SP * (wide - LABEL_GAP) / ((LABEL_CHARS + ENOUGH) * letter);
            height = Math.max(ROW_SP, Math.min(ROW_MAX_SP, high));
            text = Math.max(TEXT_SP, Math.min(TEXT_MAX_SP, Math.min(broad, high * CHAR)));
            room = (int) ((wide - LABEL_GAP) / (sp(context, text) * CHAR)) - LABEL_CHARS;
        } else if (!names) {
            room = (int) (wide / letter);
            // Very large text in a narrow widget
            text = Math.max(TEXT_MIN_SP, TEXT_SP * Math.min(1, room / (float) LEAST));
            room = Math.max(room, LEAST);
        }
        measure(views, height, text);

        for (int[] ids : ROWS) {
            int shown = ids[3] < count ? View.VISIBLE : View.GONE;
            views.setViewVisibility(ids[0], shown);
            views.setViewVisibility(ids[2], shown);
            views.setViewVisibility(ids[1], names ? View.VISIBLE : View.GONE);
        }
        views.setViewVisibility(R.id.label_palette, names ? View.VISIBLE : View.GONE);
        for (int id : new int[] {R.id.key_line, R.id.key_palette, R.id.value_palette})
            views.setViewVisibility(id, palette ? View.VISIBLE : View.GONE);
        float beside = names ? wide - LABEL_GAP - LABEL_CHARS * sp(context, text) * CHAR : wide;
        for (int i = 0; i < DOTS.length; i++)
            views.setViewVisibility(
                    DOTS[i], (i + 1) * DOT <= beside + 11 ? View.VISIBLE : View.GONE);

        text(
                context,
                views,
                R.id.value_host,
                R.string.host,
                Units.fit(room, values.model, Build.DEVICE));
        text(
                context,
                views,
                R.id.value_os,
                R.string.os,
                Units.fit(room, "JesusOS (Android " + Build.VERSION.RELEASE + ")", "JesusOS"));
        text(
                context,
                views,
                R.id.value_build,
                R.string.build,
                Units.fit(room, Build.ID + " · " + values.built, values.built));
        String kernel = Units.kernel(System.getProperty("os.version", ""));
        text(
                context,
                views,
                R.id.value_kernel,
                R.string.kernel,
                Units.fit(room, "Linux " + kernel, kernel));
        text(
                context,
                views,
                R.id.value_cpu,
                R.string.cpu,
                Units.fit(room, values.chip + " · " + values.cores, values.cores));
        text(
                context,
                views,
                R.id.value_battery,
                R.string.battery,
                Units.fit(room, values.battery + values.charging, values.battery));
        share(context, views, R.id.value_disk, R.string.disk, room, values.diskUsed, values.disk);
        share(context, views, R.id.value_memory, R.string.memory, room, values.memUsed, values.mem);

        // Counts from boot in the launcher, without waking this app.
        views.setChronometer(R.id.value_uptime, 0, null, true);
        // Days and hours instead of 55:04:12. Older launchers only have the plain clock.
        if (Build.VERSION.SDK_INT >= 37)
            views.setBoolean(R.id.value_uptime, "setUseAdaptiveFormat", true);

        views.setOnClickPendingIntent(
                android.R.id.background, open(context, Settings.ACTION_DEVICE_INFO_SETTINGS));
        return views;
    }

    /** For every size, because a resized widget keeps its views and what an earlier size set. */
    private static void measure(RemoteViews views, float row, float text) {
        for (int[] ids : ROWS) {
            views.setViewLayoutHeight(ids[0], row, TypedValue.COMPLEX_UNIT_SP);
            views.setViewLayoutHeight(ids[2], row, TypedValue.COMPLEX_UNIT_SP);
            views.setTextViewTextSize(ids[1], TypedValue.COMPLEX_UNIT_SP, text);
            views.setTextViewTextSize(ids[2], TypedValue.COMPLEX_UNIT_SP, text);
        }
        views.setViewLayoutHeight(R.id.key_palette, row, TypedValue.COMPLEX_UNIT_SP);
        views.setViewLayoutHeight(R.id.value_palette, row, TypedValue.COMPLEX_UNIT_SP);
        views.setTextViewTextSize(R.id.label_palette, TypedValue.COMPLEX_UNIT_SP, text);
    }

    private static void text(
            Context context, RemoteViews views, int id, int name, CharSequence value) {
        views.setTextViewText(id, value);
        views.setContentDescription(id, context.getString(name) + ": " + value);
    }

    private static void share(
            Context context, RemoteViews views, int id, int name, int room, long used, long total) {
        if (total <= 0 || used < 0) {
            text(context, views, id, name, context.getString(R.string.unknown));
            return;
        }
        int percent = Units.percent(used, total);
        String end = " (" + percent + "%)", brief = " " + percent + "%";
        String text =
                Units.fit(
                        room,
                        Units.of(used, total, true) + end,
                        Units.of(used, total, false) + brief,
                        percent + "%");
        SpannableString value = new SpannableString(text);
        int number = text.lastIndexOf(percent + "%");
        value.setSpan(
                new ForegroundColorSpan(
                        context.getColor(percent >= WARN ? R.color.w_error : R.color.w_secondary)),
                number,
                number + (percent + "%").length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text(context, views, id, name, value);
    }

    static PendingIntent open(Context context, String action) {
        return PendingIntent.getActivity(
                context,
                0,
                new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE);
    }

    /** Text sizes in dp, because widget sizes are in dp. */
    static float sp(Context context, float value) {
        var metrics = context.getResources().getDisplayMetrics();
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)
                / metrics.density;
    }

    /** What can change, read once for all widgets. */
    static final class Values {
        final String model, built, chip, cores, battery, charging;
        final long diskUsed, disk, memUsed, mem;
        private final int color;
        private final boolean bright;

        Values(Context context) {
            color = context.getColor(R.color.w_secondary);
            bright = WidgetSizes.brightWallpaper(context);
            model = Build.MODEL;
            built =
                    DateFormat.format(
                                    DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMd"),
                                    new Date(Build.TIME))
                            .toString();
            chip =
                    Build.UNKNOWN.equals(Build.SOC_MODEL)
                            ? Build.SUPPORTED_ABIS[0]
                            : Build.SOC_MODEL;
            int count = Runtime.getRuntime().availableProcessors();
            cores = context.getResources().getQuantityString(R.plurals.cores, count, count);

            Intent state =
                    context.getApplicationContext()
                            .registerReceiver(
                                    null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int level = state == null ? -1 : state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = state == null ? -1 : state.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            boolean known =
                    level >= 0
                            && scale > 0
                            && state.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true);
            battery =
                    known ? Units.percent(level, scale) + "%" : context.getString(R.string.unknown);
            boolean plugged = known && state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            charging = plugged ? " · " + context.getString(R.string.plugged) : "";

            long total = -1, used = -1;
            try {
                StatFs data = new StatFs(Environment.getDataDirectory().getPath());
                total = data.getTotalBytes();
                used = total - data.getAvailableBytes();
            } catch (IllegalArgumentException missing) {
                // Shown as unknown.
            }
            disk = total;
            diskUsed = used;

            Sampler memory = new Sampler();
            memory.readMemory();
            mem = memory.memTotal;
            memUsed = memory.memFree < 0 ? -1 : memory.memTotal - memory.memFree;
        }

        /** Changes when the widget would look different. */
        String signature() {
            return color
                    + (bright ? "bright" : "")
                    + battery
                    + charging
                    + Units.of(diskUsed, disk, true)
                    + Units.of(memUsed, mem, false);
        }
    }
}
