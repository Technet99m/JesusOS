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
import android.os.SystemClock;

/**
 * Keeps the widgets current while the home screen shows them. The launcher binds to it when one
 * becomes visible and lets go when the last one is hidden, also when the screen turns off. Nothing
 * runs here otherwise. Android's own periodic update would wake a sleeping phone.
 */
public final class Live extends Service {
    private static final long MONITOR_MS = 2_000, SAVER_MS = 10_000, INFO_MS = 30_000;
    // Use is measured between two readings.
    private static final long FIRST_MS = 500;

    // Everything below belongs to this thread. It idles without the launcher.
    private static Handler worker;
    private static final Sampler SAMPLER = new Sampler();
    private static String shown = "";
    private static long infoAt;

    private Runnable tick;

    @Override
    public IBinder onBind(Intent intent) {
        Context app = getApplicationContext();
        Handler handler = worker();
        tick =
                new Runnable() {
                    private boolean started;

                    @Override
                    public void run() {
                        long next = refresh(app, !started);
                        if (!started) next = Math.min(next, FIRST_MS);
                        started = true;
                        handler.postDelayed(this, next);
                    }
                };
        handler.post(tick);
        return new Binder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Runnable old = tick;
        // Queued behind a running tick, so it also removes the one that tick posts.
        worker().post(() -> worker().removeCallbacks(old));
        return false;
    }

    /** One update after a widget is added or resized, or the phone starts. */
    static void once(Context context, BroadcastReceiver.PendingResult result) {
        Context app = context.getApplicationContext();
        worker().post(
                        () -> {
                            SAMPLER.read();
                            monitor(app);
                            worker().postDelayed(
                                            () -> {
                                                try {
                                                    SAMPLER.read();
                                                    monitor(app);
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

    /** Updates what is due and returns the time until the next update. */
    private static long refresh(Context app, boolean first) {
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        int[] infos = manager.getAppWidgetIds(new ComponentName(app, InfoWidget.class));
        long now = SystemClock.elapsedRealtime();
        if (infos.length > 0 && (first || now - infoAt >= INFO_MS)) {
            infoAt = now;
            String current = new InfoWidget.Values(app).signature();
            if (!current.equals(shown)) InfoWidget.update(app, manager, infos);
            shown = current;
        }
        int[] monitors = manager.getAppWidgetIds(new ComponentName(app, MonitorWidget.class));
        if (monitors.length == 0) return INFO_MS;
        SAMPLER.read();
        MonitorWidget.update(app, manager, SAMPLER, monitors);
        return app.getSystemService(PowerManager.class).isPowerSaveMode() ? SAVER_MS : MONITOR_MS;
    }

    private static void monitor(Context app) {
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        int[] ids = manager.getAppWidgetIds(new ComponentName(app, MonitorWidget.class));
        MonitorWidget.update(app, manager, SAMPLER, ids);
    }
}
