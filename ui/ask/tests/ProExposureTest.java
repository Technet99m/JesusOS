/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.aperture.models;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import kotlin.Pair;
import kotlin.ranges.IntRange;
import kotlin.ranges.LongRange;

/** What Pro mode offers and sets, without a camera. */
public final class ProExposureTest {
    private static final long SECOND = 1_000_000_000L;
    private static final ExposureReading NOW = new ExposureReading(210, SECOND / 240);

    public static void main(String[] args) {
        stops();
        withoutPriority();
        withPriority();
        text();
        otherCamera();
        touches();
        readings();
        compensation();
        binding();
        flash();
        modes();
        System.out.println("ProExposureTest passed");
    }

    /** Only what the sensor can do, and never so long that the preview freezes. */
    private static void stops() {
        ManualExposure camera = camera(false, false);
        check(camera.isSupported());
        check(camera.getIsos().getFirst() == 100 && camera.getIsos().getLast() == 1000);
        check(camera.getShutters().getFirst() == SECOND / 16000);
        check(camera.getShutters().getLast() == SECOND);

        // A camera that says nothing, or has only one value, has no manual exposure
        check(!new ManualExposure(List.of(), List.of(), false, false).isSupported());
        check(!ManualExposure.Companion.of(
                        new IntRange(100, 110), new LongRange(1, SECOND), false, false)
                .isSupported());
    }

    /** One value by hand keeps the other at what the camera just used. */
    private static void withoutPriority() {
        ManualExposure camera = camera(false, false);
        ProExposure auto = new ProExposure(null, null);
        check(!auto.isFullyManual());

        ProExposure iso = auto.withIso(400, camera, NOW);
        equal(iso, new ProExposure(400, SECOND / 250));
        check(iso.isFullyManual());
        equal(iso.withShutter(SECOND / 60, camera, NOW), new ProExposure(400, SECOND / 60));
        equal(iso.withIso(null, camera, NOW), auto);
        equal(iso.withShutter(null, camera, NOW), auto);

        equal(auto.withShutter(SECOND / 30, camera, NOW), new ProExposure(200, SECOND / 30));

        // Before the first frame there is nothing to keep
        ExposureReading none = new ExposureReading(null, null);
        equal(auto.withIso(400, camera, none), new ProExposure(400, SECOND / 60));
        equal(auto.withShutter(SECOND / 30, camera, none), new ProExposure(100, SECOND / 30));
    }

    /** The camera still measures the other value. */
    private static void withPriority() {
        ManualExposure camera = camera(true, true);
        ProExposure auto = new ProExposure(null, null);

        ProExposure iso = auto.withIso(400, camera, NOW);
        equal(iso, new ProExposure(400, null));
        check(!iso.isFullyManual());
        ProExposure both = iso.withShutter(SECOND / 60, camera, NOW);
        check(both.isFullyManual());
        equal(both.withIso(null, camera, NOW), new ProExposure(null, SECOND / 60));
        equal(both.withShutter(null, camera, NOW), iso);

        // Only one of them
        ManualExposure isoOnly = camera(true, false);
        equal(both.withShutter(null, isoOnly, NOW), iso);
        equal(both.withIso(null, isoOnly, NOW), auto);
    }

    private static void text() {
        equal(ProExposure.Companion.formatShutter(SECOND / 240), "1/240");
        equal(ProExposure.Companion.formatShutter(13611), "1/73470");
        equal(ProExposure.Companion.formatShutter(SECOND / 4), "1/4");
        equal(ProExposure.Companion.formatShutter(SECOND / 2), "0.5s");
        equal(ProExposure.Companion.formatShutter(SECOND), "1s");
        equal(ProExposure.Companion.formatEv(0f), "0.0");
        equal(ProExposure.Companion.formatEv(-0.01f), "0.0");
        equal(ProExposure.Companion.formatEv(-0.6667f), "-0.7");
        equal(ProExposure.Companion.formatEv(1.3333f), "+1.3");
    }

    /** A slider may still show the values of the camera before this one. */
    private static void otherCamera() {
        ManualExposure small =
                ManualExposure.Companion.of(
                        new IntRange(100, 400), new LongRange(SECOND / 1000, SECOND / 30), false,
                        false);
        for (ProExposure now :
                List.of(new ProExposure(null, null), new ProExposure(200, SECOND / 60))) {
            equal(now.withIso(1000, small, NOW), now);
            equal(now.withShutter(SECOND, small, NOW), now);
        }
        check(new ProExposure(null, null).withIso(400, small, NOW).isFullyManual());
    }

    private static void touches() {
        TouchTracker touch = new TouchTracker(8);
        touch.down(100, 100);
        touch.move(104, 103, 1);
        check(touch.isTap());

        // Away and back, which would be a tap by where it ends
        touch.move(100, 140, 1);
        touch.move(100, 100, 1);
        check(!touch.isTap());

        // The next touch starts over from its own place
        touch.down(160, 160);
        touch.move(161, 160, 1);
        check(touch.isTap());

        // A zoom, or a second finger
        touch.zoom();
        touch.move(160, 160, 1);
        check(!touch.isTap());
        touch.down(160, 160);
        touch.move(160, 160, 2);
        touch.move(160, 160, 1);
        check(!touch.isTap());
    }

    /** Zero is no exposure, and nothing can be compared to it. */
    private static void readings() {
        equal(ExposureReading.Companion.of(0, 0L), new ExposureReading(null, null));
        equal(ExposureReading.Companion.of(-1, -1L), new ExposureReading(null, null));
        equal(ExposureReading.Companion.of(null, null), new ExposureReading(null, null));
        equal(ExposureReading.Companion.of(210, SECOND / 240), NOW);
    }

    /** 0 EV must be 0 EV, also if the camera goes further up than down. */
    private static void compensation() {
        for (IntRange range :
                List.of(new IntRange(-12, 12), new IntRange(-2, 4), new IntRange(-9, 0))) {
            int steps = range.getLast() - range.getFirst();
            for (int index = range.getFirst(); index <= range.getLast(); index++) {
                float level = ProExposure.Companion.evLevel(range, index);
                check(level >= 0 && level <= 1);
                // As Int.mapToRange in Aperture
                equal(Math.round(steps * level + range.getFirst()), index);
            }
        }
        equal(ProExposure.Companion.evLevel(new IntRange(-12, 12), 0), 0.5f);
        equal(ProExposure.Companion.evLevel(new IntRange(0, 0), 0), 0.5f);
    }

    /** Nothing that was set for one camera or mode may reach another one. */
    private static void binding() {
        ProExposure manual = new ProExposure(400, SECOND / 60), auto = new ProExposure(null, null);
        Pair<Object, CameraMode> pro = new Pair<>("back", CameraMode.PRO);
        equal(manual.afterBinding(pro, new Pair<>("back", CameraMode.PRO)), manual);
        equal(manual.afterBinding(pro, new Pair<>("front", CameraMode.PRO)), auto);
        equal(manual.afterBinding(null, pro), auto);
        for (CameraMode mode : CameraMode.values()) {
            if (mode == CameraMode.PRO) continue;
            Pair<Object, CameraMode> other = new Pair<>("back", mode);
            equal(manual.afterBinding(pro, other), auto);
            equal(manual.afterBinding(other, other), auto);
            equal(manual.afterBinding(other, pro), auto);
        }
    }

    private static void flash() {
        Set<FlashMode> all = EnumSet.of(FlashMode.OFF, FlashMode.AUTO, FlashMode.ON);
        ProExposure manual = new ProExposure(400, SECOND / 60), auto = new ProExposure(null, null);
        // Without automatic exposure there is none, not even the torch that was on before
        equal(manual.flash(FlashMode.ON, all, false), FlashMode.OFF);
        equal(manual.flash(FlashMode.ON, all, true), FlashMode.OFF);

        for (ProExposure measured : List.of(auto, new ProExposure(400, null))) {
            equal(measured.flash(FlashMode.ON, all, false), FlashMode.ON);
            equal(measured.flash(FlashMode.ON, all, true), FlashMode.TORCH);
            equal(measured.flash(FlashMode.SCREEN, all, false), FlashMode.OFF);
        }
    }

    /** An app that asked for a photo must not get a video. */
    private static void modes() {
        for (CameraMode now : CameraMode.values()) {
            for (CameraMode wanted : CameraMode.values()) {
                equal(now.switchTo(wanted, true), now);
                equal(now.switchTo(wanted, false), wanted);
            }
        }
    }

    private static ManualExposure camera(boolean isoAlone, boolean shutterAlone) {
        return ManualExposure.Companion.of(
                new IntRange(100, 1000), new LongRange(13611, 10 * SECOND), isoAlone, shutterAlone);
    }

    private static void equal(Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
