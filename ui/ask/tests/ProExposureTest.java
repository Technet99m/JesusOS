/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.aperture.models;

import java.util.List;
import java.util.Objects;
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
