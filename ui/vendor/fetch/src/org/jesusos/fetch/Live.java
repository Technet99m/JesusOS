/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.app.Service;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps the widgets current while they are on screen. The launcher holds one binding for each kind
 * of widget, for as long as one of that kind can be seen. Nothing runs here otherwise. Android's
 * own periodic update would wake a sleeping phone.
 */
public final class Live extends Service {
    // The launcher's LiveWidgets binds with these.
    static final String SHOW_SUMMARY = "org.jesusos.fetch.action.SHOW_SUMMARY";
    static final String SHOW_INFO = "org.jesusos.fetch.action.SHOW_INFO";
    static final String SHOW_MONITOR = "org.jesusos.fetch.action.SHOW_MONITOR";

    private static final long MONITOR_MS = 2_000, SAVER_MS = 10_000, INFO_MS = 30_000;
    // Use is measured between two readings.
    private static final long FIRST_MS = 500;

    // Everything below belongs to this thread. It idles while no widget is on screen.
    private static Handler worker;
    private static final Sampler SAMPLER = new Sampler();
    private static String shown = "", summarised = "";
    private static boolean monitoring;

    private final Runnable summary =
            new Runnable() {
                @Override
                public void run() {
                    summary(getApplicationContext());
                    worker().postDelayed(this, INFO_MS);
                }
            };

    private final Runnable info =
            new Runnable() {
                @Override
                public void run() {
                    info(getApplicationContext());
                    worker().postDelayed(this, INFO_MS);
                }
            };

    private final Runnable monitor =
            new Runnable() {
                @Override
                public void run() {
                    Context app = getApplicationContext();
                    SAMPLER.read();
                    monitor(app);
                    boolean saver = app.getSystemService(PowerManager.class).isPowerSaveMode();
                    worker().postDelayed(this, saver ? SAVER_MS : MONITOR_MS);
                }
            };

    @Override
    public IBinder onBind(Intent intent) {
        show(intent.getAction());
        return new Binder();
    }

    /** Instead of onBind if one kind comes back while another one kept the service running. */
    @Override
    public void onRebind(Intent intent) {
        show(intent.getAction());
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Queued behind a running update, so this also removes the one it posts.
        if (SHOW_SUMMARY.equals(intent.getAction())) {
            worker().post(() -> worker().removeCallbacks(summary));
        } else if (SHOW_INFO.equals(intent.getAction())) {
            worker().post(() -> worker().removeCallbacks(info));
        } else if (SHOW_MONITOR.equals(intent.getAction())) {
            worker().post(
                            () -> {
                                worker().removeCallbacks(monitor);
                                monitoring = false;
                                SAMPLER.pause();
                            });
        }
        // Asks for onRebind.
        return true;
    }

    private void show(String action) {
        if (SHOW_SUMMARY.equals(action)) {
            worker().post(summary);
        } else if (SHOW_INFO.equals(action)) {
            worker().post(info);
        } else if (SHOW_MONITOR.equals(action)) {
            worker().post(
                            () -> {
                                monitoring = true;
                                SAMPLER.read();
                                worker().postDelayed(monitor, FIRST_MS);
                            });
        }
    }

    /** One update after a widget is added or resized, or the phone starts. */
    static void once(Context context, BroadcastReceiver.PendingResult result) {
        Context app = context.getApplicationContext();
        worker().post(
                        () -> {
                            if (monitoring) {
                                // The next reading is due soon. Only the size is new.
                                monitor(app);
                                result.finish();
                                return;
                            }
                            SAMPLER.pause();
                            SAMPLER.read();
                            monitor(app);
                            worker().postDelayed(
                                            () -> {
                                                try {
                                                    // On screen by now, so already up to date
                                                    if (monitoring) return;
                                                    SAMPLER.read();
                                                    monitor(app);
                                                    SAMPLER.pause();
                                                } finally {
                                                    result.finish();
                                                }
                                            },
                                            FIRST_MS);
                        });
    }

    private static synchronized Handler worker() {
        if (worker == null) {
            HandlerThread thread = new HandlerThread("live-widgets");
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        return worker;
    }

    private static void summary(Context app) {
        FetchWidget.Values values = new FetchWidget.Values(app);
        String current = values.signature();
        if (current.equals(summarised)) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        int[] ids = manager.getAppWidgetIds(new ComponentName(app, FetchWidget.class));
        FetchWidget.update(app, manager, values, ids);
        summarised = current;
    }

    private static void info(Context app) {
        String current = new InfoWidget.Values(app).signature();
        if (current.equals(shown)) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        InfoWidget.update(
                app, manager, manager.getAppWidgetIds(new ComponentName(app, InfoWidget.class)));
        shown = current;
    }

    private static void monitor(Context app) {
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        int[] ids = manager.getAppWidgetIds(new ComponentName(app, MonitorWidget.class));
        MonitorWidget.update(app, manager, SAMPLER, ids);
    }
}
