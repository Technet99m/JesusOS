/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/** CPU, memory and network with their recent past, laid out like btop. */
public final class MonitorWidget extends AppWidgetProvider {
    private static final float WIDE = 250, TALL = 240, SHORT = 135;
    // The outer padding of the layouts, and of a box.
    private static final float SIDES = 18, ENDS = 16, BOX_SIDES = 18, BOX_END = 7, BETWEEN = 7;
    private static final float TITLE_SP = 16, STAT_SP = 16, METER = 11;
    private static final int CPU_ROWS = 9, NET_ROWS = 5;
    private static final float CORE_SP = 17, CHAR = .6f;
    private static final float VALUE_TEXT_SP = 13, STAT_TEXT_SP = 12, SIDE_TEXT_SP = 11;
    // What a row of the smallest layout must hold: "mem 100%", and with words "down 877K".
    private static final float SMALL_LETTERS = 8.01f, SMALL_HEAD = 7.01f;
    private static final int SMALL_WORDS = 9;
    private static final int[] SMALL_TEXTS = {
        R.id.mem_label, R.id.mem_used, R.id.rx_label, R.id.rx, R.id.tx_label, R.id.tx
    };
    private static final int[] SMALL_ROWS = {R.id.head, R.id.mem_row, R.id.box_rx, R.id.box_tx};
    // The least height for a network graph beside the load
    private static final float NET_LEAST = 12;
    // An idle phone still moves a few bytes. Don't blow them up to full height.
    private static final float NET_FLOOR = 32 * 1024;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        Live.once(context, goAsync());
    }

    @Override
    public void onAppWidgetOptionsChanged(
            Context context, AppWidgetManager manager, int id, Bundle options) {
        Live.once(context, goAsync());
    }

    static void update(Context context, AppWidgetManager manager, Sampler now, int... ids) {
        for (int id : ids)
            manager.updateAppWidget(
                    id, WidgetSizes.build(context, manager, id, size -> build(context, now, size)));
    }

    static RemoteViews build(Context context, Sampler now, SizeF size) {
        // Larger text needs the simpler layouts.
        float scale = InfoWidget.sp(context, 12) / 12;
        boolean wide = size.getWidth() >= WIDE * scale;
        if (wide && size.getHeight() >= TALL * scale) return full(context, now, size);
        return wide && size.getHeight() >= SHORT * scale
                ? wide(context, now, size)
                : small(context, now, size);
    }

    private static RemoteViews full(Context context, Sampler now, SizeF size) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.monitor);
        float width = size.getWidth() - SIDES, height = size.getHeight() - ENDS - 4;
        float title = InfoWidget.sp(context, TITLE_SP), stat = InfoWidget.sp(context, STAT_SP);
        float upper = height * 1.25f / 2.25f - title - BOX_END;
        float lower = height / 2.25f - title - BOX_END;

        head(context, views, now, width - BOX_SIDES);
        int lines = cores(context, views, now, width - BOX_SIDES);
        float past = upper - (lines == 0 ? 0 : 5 + lines * InfoWidget.sp(context, CORE_SP));
        cpuGraph(context, views, now, width - BOX_SIDES, past);

        float half = (width - BETWEEN) / 2 - BOX_SIDES;
        int rows = Math.max(1, (int) (lower / (stat + METER)));
        memory(context, views, now, half);
        cache(context, views, now, half, rows);
        network(context, views, now, half);
        // A dp between them
        float net = load(context, views, now, half, lower - 2 * stat - 1, 2 * NET_LEAST) / 2;
        netGraph(context, views, R.id.rx_graph, now, half, net, false);
        netGraph(context, views, R.id.tx_graph, now, half, net, true);
        return views;
    }

    private static RemoteViews wide(Context context, Sampler now, SizeF size) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.monitor_wide);
        float width = size.getWidth() - SIDES - BETWEEN, height = size.getHeight() - ENDS;
        float title = InfoWidget.sp(context, TITLE_SP), stat = InfoWidget.sp(context, STAT_SP);
        float left = width * 1.2f / 2.2f - BOX_SIDES, right = width / 2.2f - BOX_SIDES;
        head(context, views, now, left);
        cpuGraph(context, views, now, left, height - title - BOX_END);
        memory(context, views, now, right);
        network(context, views, now, right);
        float net = height - 2 * (title + BOX_END) - 2 - 3 * stat - METER;
        net = load(context, views, now, right, net, NET_LEAST);
        netGraph(context, views, R.id.rx_graph, now, right, net, false);
        return views;
    }

    private static RemoteViews small(Context context, Sampler now, SizeF size) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.monitor_small);
        float width = size.getWidth() - SIDES - BOX_SIDES;
        // Text grows with the setting until "mem 100%" fills the widget. A number
        // that is cut off could pass for another one.
        float text = Math.min(InfoWidget.sp(context, STAT_TEXT_SP), width / (SMALL_LETTERS * CHAR));
        float stat = text * STAT_SP / STAT_TEXT_SP;
        for (int id : SMALL_TEXTS)
            views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, text);
        // The title row also has corners and padding, twice the sides of the box.
        float head = Math.min(text, (width - BOX_SIDES) / (SMALL_HEAD * CHAR));
        views.setTextViewTextSize(R.id.cpu_label, TypedValue.COMPLEX_UNIT_DIP, head);
        views.setTextViewTextSize(R.id.cpu, TypedValue.COMPLEX_UNIT_DIP, head);
        for (int id : SMALL_ROWS)
            views.setViewLayoutHeight(id, stat, TypedValue.COMPLEX_UNIT_DIP);
        float height =
                size.getHeight()
                        - ENDS
                        - stat
                        - BOX_END
                        - stat
                        - METER;
        // The rates go first if there is little room.
        views.setViewVisibility(R.id.box_tx, height >= 2 * stat ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.box_rx, height >= stat ? View.VISIBLE : View.GONE);
        height -= height >= 2 * stat ? 2 * stat : height >= stat ? stat : 0;
        head(context, views, now, width);
        cpuGraph(context, views, now, width, height);
        memory(context, views, now, width);
        int letters = (int) (width / (text * CHAR));
        boolean words = letters >= SMALL_WORDS;
        views.setTextViewText(
                R.id.rx_label, context.getString(words ? R.string.net_down : R.string.net_down_short));
        views.setTextViewText(
                R.id.tx_label, context.getString(words ? R.string.net_up : R.string.net_up_short));
        network(context, views, now, letters - (words ? 5 : 2));
        return views;
    }

    private static void head(Context context, RemoteViews views, Sampler now, float width) {
        String unknown = context.getString(R.string.unknown);
        String cpu =
                now.cpu != null
                        ? Math.round(now.cpu.total * 100) + "%"
                        : now.cpuAllowed ? "…" : unknown;
        views.setTextViewText(R.id.cpu, cpu);
        views.setContentDescription(R.id.cpu, context.getString(R.string.cpu) + ": " + cpu);

        // Tells how old the readings are if a launcher doesn't keep the widget running.
        String pattern = DateFormat.is24HourFormat(context) ? "Hms" : "hms";
        String time =
                DateFormat.format(
                                DateFormat.getBestDateTimePattern(Locale.getDefault(), pattern),
                                new Date())
                        .toString();
        // Between the title and the use, with their padding and the corners
        float border =
                width
                        - 24
                        - 3 * InfoWidget.sp(context, 12) * CHAR
                        - 4 * InfoWidget.sp(context, VALUE_TEXT_SP) * CHAR;
        boolean fits = time.length() <= letters(context, border, SIDE_TEXT_SP);
        views.setTextViewText(R.id.time, time);
        views.setViewVisibility(R.id.time, fits ? View.VISIBLE : View.GONE);
        views.setOnClickPendingIntent(
                android.R.id.background,
                InfoWidget.open(context, Intent.ACTION_POWER_USAGE_SUMMARY));
        views.setOnClickPendingIntent(
                R.id.box_net, InfoWidget.open(context, Settings.ACTION_DATA_USAGE_SETTINGS));
        views.setOnClickPendingIntent(
                R.id.box_mem, InfoWidget.open(context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS));
    }

    private static void cpuGraph(
            Context context, RemoteViews views, Sampler now, float width, float height) {
        if (!now.cpuAllowed || height < 8) {
            views.setViewVisibility(R.id.cpu_graph, View.INVISIBLE);
            return;
        }
        views.setViewVisibility(R.id.cpu_graph, View.VISIBLE);
        views.setImageViewBitmap(
                R.id.cpu_graph,
                Graph.area(
                        context.getResources().getDisplayMetrics(),
                        now.cpuPast::latest,
                        width,
                        height,
                        CPU_ROWS,
                        false,
                        context.getColor(R.color.w_primary)));
    }

    /** Fills the grid of cores and returns how many lines it takes. */
    private static int cores(Context context, RemoteViews views, Sampler now, float width) {
        Map<Integer, Float> cores = now.cpu == null ? Map.of() : now.cpu.cores;
        int room = letters(context, width, SIDE_TEXT_SP);
        // "c0 100%" and two spaces
        int columns = Math.max(1, Math.min((room + 2) / 9, 4));
        // Spread a full line of cores over the box.
        String gap =
                " ".repeat(columns < 2 ? 2 : Math.max(2, (room - 7 * columns) / (columns - 1)));
        SpannableStringBuilder text = new SpannableStringBuilder();
        int index = 0;
        for (Map.Entry<Integer, Float> core : cores.entrySet()) {
            // Two lines are enough. More cores than that only show in the graph.
            if (index == 2 * columns) break;
            if (index > 0) text.append(index % columns == 0 ? "\n" : gap);
            text.append("c").append(String.valueOf(core.getKey()));
            int percent = Math.round(core.getValue() * 100);
            int start = text.length();
            text.append(
                    String.format(
                            Locale.getDefault(), core.getKey() < 10 ? "%4d%%" : "%3d%%", percent));
            int color =
                    percent >= 80 ? R.color.w_error : R.color.w_text;
            text.setSpan(
                    new ForegroundColorSpan(context.getColor(color)),
                    start,
                    text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            index++;
        }
        views.setTextViewText(R.id.cores, text);
        views.setViewVisibility(R.id.cores, index == 0 ? View.GONE : View.VISIBLE);
        return (index + columns - 1) / columns;
    }

    private static void memory(Context context, RemoteViews views, Sampler now, float width) {
        long used = now.memFree < 0 ? -1 : now.memTotal - now.memFree;
        share(
                context,
                views,
                R.id.mem_used,
                R.id.mem_meter,
                R.string.memory,
                used,
                now.memTotal,
                width);
    }

    /** The other meters, as far as there are rows for them. */
    private static void cache(
            Context context, RemoteViews views, Sampler now, float width, int rows) {
        share(
                context,
                views,
                R.id.mem_cache,
                R.id.cache_meter,
                R.string.cache,
                now.memCache,
                now.memTotal,
                width);
        views.setViewVisibility(R.id.disk, rows >= 2 ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.cached, rows >= 3 ? View.VISIBLE : View.GONE);
        boolean swap = now.swapTotal > 0 && rows >= 4;
        views.setViewVisibility(R.id.swap, swap ? View.VISIBLE : View.GONE);
        if (swap)
            share(
                    context,
                    views,
                    R.id.swap_used,
                    R.id.swap_meter,
                    R.string.swap,
                    now.swapTotal - now.swapFree,
                    now.swapTotal,
                    width);
        long total = -1, used = -1;
        try {
            StatFs data = new StatFs(Environment.getDataDirectory().getPath());
            total = data.getTotalBytes();
            used = total - data.getAvailableBytes();
        } catch (IllegalArgumentException missing) {
            // Shown as unknown.
        }
        share(
                context,
                views,
                R.id.disk_used,
                R.id.disk_meter,
                R.string.disk,
                used,
                total,
                width);
    }

    private static void share(
            Context context,
            RemoteViews views,
            int value,
            int meter,
            int name,
            long used,
            long total,
            float width) {
        boolean known = total > 0 && used >= 0;
        String text = context.getString(R.string.unknown);
        if (known) {
            String percent = Units.percent(used, total) + "%", amount = Units.size(used);
            // "cache" is the longest label. All rows leave the same room.
            int room = letters(context, width, STAT_TEXT_SP) - 6;
            text =
                    Units.fit(
                            room,
                            amount + " " + percent,
                            Units.brief(amount) + " " + percent,
                            percent);
        }
        views.setTextViewText(value, text);
        views.setContentDescription(value, context.getString(name) + ": " + text);
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        views.setImageViewBitmap(
                meter,
                Graph.meter(
                        metrics,
                        width,
                        known ? used / (float) total : 0,
                        context.getColor(R.color.w_primary),
                        context.getColor(R.color.w_empty)));
    }

    private static void network(Context context, RemoteViews views, Sampler now, float width) {
        // Beside "down" and a space
        network(context, views, now, letters(context, width, STAT_TEXT_SP) - 5);
    }

    private static void network(Context context, RemoteViews views, Sampler now, int room) {
        rate(context, views, R.id.rx, R.string.received, now, now.rx, room);
        rate(context, views, R.id.tx, R.string.sent, now, now.tx, room);
    }

    private static void rate(
            Context context,
            RemoteViews views,
            int id,
            int name,
            Sampler now,
            float rate,
            int room) {
        String text =
                !now.netKnown
                        ? context.getString(R.string.unknown)
                        : Float.isNaN(rate) ? "…" : Units.rate(rate);
        String brief = Units.brief(text);
        // Never cut a number. "877K" still says enough.
        views.setTextViewText(id, Units.fit(room, text, brief, brief.replace("/s", "")));
        views.setContentDescription(id, context.getString(name) + ": " + text);
    }

    /** Shows the load if it leaves enough height for the graph, and returns what is left. */
    private static float load(
            Context context,
            RemoteViews views,
            Sampler now,
            float width,
            float height,
            float least) {
        float rest = height - InfoWidget.sp(context, STAT_SP);
        boolean shown = !now.load.isEmpty() && rest >= least;
        views.setViewVisibility(R.id.load_row, shown ? View.VISIBLE : View.GONE);
        if (!shown) return height;
        int room = letters(context, width, STAT_TEXT_SP) - 5;
        String text = Units.fit(room, String.join(" ", now.load), now.load.get(0));
        views.setTextViewText(R.id.load, text);
        views.setContentDescription(R.id.load, context.getString(R.string.load) + ": " + text);
        return rest;
    }

    private static void netGraph(
            Context context,
            RemoteViews views,
            int id,
            Sampler now,
            float width,
            float height,
            boolean sent) {
        if (height < 5) {
            views.setViewVisibility(id, View.INVISIBLE);
            return;
        }
        views.setViewVisibility(id, View.VISIBLE);
        History past = sent ? now.txPast : now.rxPast;
        views.setImageViewBitmap(
                id,
                Graph.area(
                        context.getResources().getDisplayMetrics(),
                        columns -> {
                            float[] values = past.latest(columns);
                            float top = History.top(values, NET_FLOOR);
                            // A square root keeps small traffic visible beside a large download.
                            for (int i = 0; i < columns; i++)
                                values[i] = (float) Math.sqrt(values[i] / top);
                            return values;
                        },
                        width,
                        height,
                        NET_ROWS,
                        sent,
                        context.getColor(R.color.w_primary)));
    }

    private static int letters(Context context, float width, float text) {
        return (int) (width / (InfoWidget.sp(context, text) * CHAR));
    }
}
