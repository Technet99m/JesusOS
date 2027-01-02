/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.PowerManager;
import com.android.launcher3.widget.LauncherAppWidgetHostView;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** The launcher and the service together: each kind of widget only works while it is on screen. */
public final class LiveTest {
    /** Binds like ActivityManager: once per action, then onRebind if onUnbind asked for it. */
    private static final class Phone extends Context {
        final Map<ServiceConnection, Intent> bound = new HashMap<>();
        private final Map<ServiceConnection, Context> owners = new HashMap<>();
        private final Set<String> known = new HashSet<>(), again = new HashSet<>();
        private Service service;

        @Override
        public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            return bind(this, intent, connection);
        }

        @Override
        public void unbindService(ServiceConnection connection) {
            unbind(this, connection);
        }

        boolean bind(Context owner, Intent intent, ServiceConnection connection) {
            owners.put(connection, owner);
            if (service == null) service = new Live();
            bound.put(connection, intent);
            if (known.add(intent.getAction())) service.onBind(intent);
            else if (again.remove(intent.getAction())) service.onRebind(intent);
            return true;
        }

        /** Like LoadedApk, which keeps the connections of each context apart. */
        void unbind(Context owner, ServiceConnection connection) {
            if (!owners.remove(connection, owner))
                throw new IllegalArgumentException("Service not registered: " + connection);
            Intent intent = bound.remove(connection);
            if (service.onUnbind(intent)) again.add(intent.getAction());
            if (!bound.isEmpty()) return;
            service = null;
            known.clear();
            again.clear();
        }
    }

    /** The home screen in Settings, which is its own application context. */
    private static final class Preview extends Context {
        @Override
        public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            return PHONE.bind(this, intent, connection);
        }

        @Override
        public void unbindService(ServiceConnection connection) {
            PHONE.unbind(this, connection);
        }
    }

    private static final Phone PHONE = new Phone();

    public static void main(String[] args) {
        var info = new LauncherAppWidgetHostView(PHONE, 1, "InfoWidget");
        var monitor = new LauncherAppWidgetHostView(PHONE, 2, "MonitorWidget");
        var other = new LauncherAppWidgetHostView(PHONE, 3, "MonitorWidget");

        // The monitor is on another page, which the launcher doesn't hide.
        info.onVisibilityAggregated(true);
        monitor.onVisibilityAggregated(true);
        move(true, info);
        expect("info 3, monitor 0, read 0", work(60_000));
        // Swipe there: a first reading to compare with, then one every two seconds.
        move(false, info);
        move(true, monitor);
        expect("info 0, monitor 0, read 1", work(499));
        expect("info 0, monitor 6, read 6", work(10_001));
        PowerManager.saver = true;
        work(2_000);
        expect("info 0, monitor 3, read 3", work(30_000));
        PowerManager.saver = false;
        work(10_000);

        // Both, then only the info widget. The service stays, the monitor stops.
        move(true, info);
        work(6_000);
        move(false, monitor);
        expect("info 2, monitor 0, read 0", work(60_000));
        // Back after three seconds, which is a break in the graph and not one long reading.
        move(true, monitor);
        work(5_000);
        move(false, monitor);
        work(3_000);
        move(true, monitor);
        work(5_000);
        expect("[1000.0, 1000.0, 1000.0, NaN, 1000.0, 1000.0, 1000.0]", received(7));

        // Of two monitors one is enough.
        other.onVisibilityAggregated(true);
        move(true, other);
        move(false, monitor);
        work(1_000);
        expect("info 1, monitor 15, read 15", work(30_000));

        // Another app, or the screen turns off
        for (var view : new LauncherAppWidgetHostView[] {info, monitor, other})
            view.onVisibilityAggregated(false);
        expect("info 0, monitor 0, read 0", work(600_000));
        expect(0, PHONE.bound.size());
        expect(0, Handler.waiting());
        expect(0, LauncherAppWidgetHostView.WINDOW.size());

        // Gone again before there is anything to show
        monitor.onVisibilityAggregated(true);
        move(true, monitor);
        work(200);
        move(false, monitor);
        expect("info 0, monitor 0, read 0", work(60_000));

        // Added or resized while hidden: one update, not joined with what follows
        var result = new BroadcastReceiver.PendingResult();
        Live.once(PHONE, result);
        expect("info 0, monitor 2, read 2", work(3_000));
        expect(1, result.finished);
        move(true, monitor);
        work(500);
        expect("[NaN, 1000.0, NaN, 1000.0]", received(4));
        // Resized while visible
        Live.once(PHONE, result);
        expect("info 0, monitor 1, read 0", work(1));
        expect(2, result.finished);
        // Shown between the two readings of an update
        move(false, monitor);
        work(0);
        Live.once(PHONE, result);
        work(100);
        move(true, monitor);
        expect("info 0, monitor 1, read 2", work(500));
        expect(3, result.finished);

        // The app was updated.
        for (var connection : Set.copyOf(PHONE.bound.keySet())) connection.onBindingDied(null);
        expect(1, PHONE.bound.size());
        work(500);
        expect("info 0, monitor 5, read 5", work(10_000));
        monitor.onVisibilityAggregated(false);

        summary(info, monitor);
        for (String kind : new String[] {"FetchWidget", "InfoWidget", "MonitorWidget"})
            previews(kind);

        // A preview in the widget picker needs no readings.
        for (String kind : new String[] {"FetchWidget", "InfoWidget", "MonitorWidget"}) {
            var preview = new LauncherAppWidgetHostView(PHONE, -1, kind);
            preview.onVisibilityAggregated(true);
            move(true, preview);
        }
        expect(0, PHONE.bound.size());
        System.out.println("widgets on and off screen: ok");
    }

    /** The summary of the default home screen, alone and beside the other two. */
    private static void summary(
            LauncherAppWidgetHostView info, LauncherAppWidgetHostView monitor) {
        var summary = new LauncherAppWidgetHostView(PHONE, 4, "FetchWidget");
        // Placed on a page that isn't shown
        move(false, summary);
        summary.onVisibilityAggregated(true);
        move(false, summary);
        expect("summary 0/0, info 0, monitor 0, read 0", all(60_000));
        // At once, then every 30 seconds, without the monitor's readings
        move(true, summary);
        expect("summary 1/1, info 0, monitor 0, read 0", all(0));
        expect("summary 2/2, info 0, monitor 0, read 0", all(60_000));
        // Nothing to draw if nothing changed
        FetchWidget.steady = "same";
        expect("summary 2/1, info 0, monitor 0, read 0", all(60_000));
        FetchWidget.steady = null;

        // Swiped away and back
        move(false, summary);
        expect("summary 0/0, info 0, monitor 0, read 0", all(600_000));
        expect(0, Handler.waiting());
        move(true, summary);
        expect("summary 1/1, info 0, monitor 0, read 0", all(1));

        // All three, then each one stops without the others
        info.onVisibilityAggregated(true);
        monitor.onVisibilityAggregated(true);
        move(true, info);
        move(true, monitor);
        expect(3, PHONE.bound.size());
        all(500);
        expect("summary 2/2, info 2, monitor 30, read 30", all(60_000));
        move(false, summary);
        expect("summary 0/0, info 2, monitor 30, read 30", all(60_000));
        // Comes back to the running service
        move(true, summary);
        expect("summary 1/1, info 0, monitor 0, read 0", all(0));
        move(false, info);
        move(false, monitor);
        expect("summary 2/2, info 0, monitor 0, read 0", all(60_000));

        // The screen turns off and on
        summary.onVisibilityAggregated(false);
        expect("summary 0/0, info 0, monitor 0, read 0", all(600_000));
        expect(0, PHONE.bound.size());
        expect(0, Handler.waiting());
        summary.onVisibilityAggregated(true);
        move(true, summary);
        expect("summary 1/1, info 0, monitor 0, read 0", all(0));

        for (var view : new LauncherAppWidgetHostView[] {summary, info, monitor})
            view.onVisibilityAggregated(false);
        all(0);
        expect(0, Handler.waiting());
    }

    /** The same widget at home and in previews, which overlap while the palette changes. */
    private static void previews(String kind) {
        var home = new LauncherAppWidgetHostView(PHONE, 5, kind);
        var preview = new LauncherAppWidgetHostView(new Preview(), 5, kind);
        var next = new LauncherAppWidgetHostView(new Preview(), 5, kind);
        for (var views : new LauncherAppWidgetHostView[][] {
                {home, preview}, {preview, home}, {preview, next}, {preview, next, home}}) {
            for (boolean updated : new boolean[] {false, true}) {
                for (var view : views) {
                    view.onVisibilityAggregated(true);
                    move(true, view);
                }
                // One binding for all of them, from the first
                var first = PHONE.bound.keySet().iterator().next();
                expect(1, PHONE.bound.size());
                expect(views[0].getContext(), PHONE.owners.get(first));
                for (int i = 0; i < views.length - 1; i++) views[i].onVisibilityAggregated(false);
                expect(Set.of(first), PHONE.bound.keySet());
                var last = first;
                if (updated) {
                    // The first is gone by now, but the binding is still its own.
                    first.onBindingDied(null);
                    last = PHONE.bound.keySet().iterator().next();
                    expect(false, first == last);
                    expect(views[0].getContext(), PHONE.owners.get(last));
                    // Too late, it was replaced.
                    first.onBindingDied(null);
                    expect(Set.of(last), PHONE.bound.keySet());
                }
                views[views.length - 1].onVisibilityAggregated(false);
                expect(0, PHONE.bound.size());
                // Too late, nothing is on screen.
                last.onBindingDied(null);
                expect(0, PHONE.bound.size());
                all(0);
                expect(0, Handler.waiting());
            }
        }
        expect(0, LauncherAppWidgetHostView.WINDOW.size());
    }

    /** Like work, with the summary's readings and updates. */
    private static String all(long ms) {
        FetchWidget.reads = FetchWidget.updates = 0;
        String others = work(ms);
        return "summary %d/%d, %s".formatted(FetchWidget.reads, FetchWidget.updates, others);
    }

    private static void move(boolean onScreen, LauncherAppWidgetHostView view) {
        view.onScreen = onScreen;
        LauncherAppWidgetHostView.WINDOW.draw();
    }

    /** Lets time pass and counts what was done. */
    private static String work(long ms) {
        InfoWidget.reads = MonitorWidget.updates = TrafficStats.reads = 0;
        Handler.advance(ms);
        return "info %d, monitor %d, read %d"
                .formatted(InfoWidget.reads, MonitorWidget.updates, TrafficStats.reads);
    }

    private static String received(int count) {
        return Arrays.toString(MonitorWidget.shown.rxPast.latest(count));
    }

    private static void expect(Object expected, Object actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
