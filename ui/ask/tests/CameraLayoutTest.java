/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.aperture.models;

/** The camera's controls in windows of every height, without a device. */
public final class CameraLayoutTest {
    private static final int SETTINGS = 62, SHUTTER = 88, MODES = 56;
    /** About what three lines of text need. */
    private static final int DRAWER = 120;

    public static void main(String[] args) {
        phone();
        shortWindows();
        everyHeight();
        System.out.println("CameraLayoutTest passed");
    }

    /** Nothing covers the picture on a phone, and the frame is as wide as it can be. */
    private static void phone() {
        CameraLayout layout = CameraLayout.Companion.of(412, 915, 24, 24, 4f / 3, 1, DRAWER);
        check(layout.getPictureWidth() == 380 && layout.getPictureHeight() == 507, layout);
        check(layout.getPictureTop() == 52 && layout.getOverlap() == 0, layout);
        check(layout.getSettingsTop() == 52 + 507 && layout.getHasTitle(), layout);
        check(layout.getModesTop() == 915 - 24 - 8 - MODES, layout);
        // As much space above the shutter as below it
        int above = layout.getShutterTop() - layout.getSettingsTop() - SETTINGS;
        int below = layout.getModesTop() - layout.getShutterTop() - SHUTTER;
        // The exposure slider stays in the middle of the picture
        check(layout.getExposureHeight() == 250, layout);
        check(layout.getExposureTop() == 52 + (507 - 250) / 2, layout);
        check(layout.getLensesTop() != null && layout.getZoomTop() != null, layout);
        check(above >= 0 && Math.abs(above - below) <= 1, layout);
    }

    /** What goes first when the window gets shorter, and that all of it comes back. */
    private static void shortWindows() {
        // The lens buttons are where the title would be
        CameraLayout layout = CameraLayout.Companion.of(412, 320, 24, 24, 4f / 3, 1, DRAWER);
        check(layout.getSettingsTop() == 82 && layout.getLensesTop() == 25, layout);
        check(!layout.getHasTitle() && layout.getZoomTop() == null, layout);
        check(layout.getExposureTop() == null, layout);

        // Then there is no room for them either, and they must not go behind the status bar
        layout = CameraLayout.Companion.of(412, 310, 24, 24, 4f / 3, 1, DRAWER);
        check(layout.getSettingsTop() != null && layout.getLensesTop() == null, layout);

        layout = CameraLayout.Companion.of(412, 250, 24, 24, 4f / 3, 1, DRAWER);
        check(layout.getSettingsTop() == null, layout);

        // The title stays away as long as there are no lens buttons
        for (int height = 311; height <= 318; height++) {
            layout = CameraLayout.Companion.of(412, height, 24, 24, 4f / 3, 1, DRAWER);
            check(layout.getLensesTop() == null && !layout.getHasTitle(), layout);
        }

        // Here the sliders would cover each other, so CameraActivity only shows one at a time
        layout = CameraLayout.Companion.of(412, 506, 24, 24, 4f / 3, 1, DRAWER);
        check(layout.getZoomTop() == 150 && layout.getExposureTop() == 76, layout);
        check(layout.getExposureHeight() == 111 && layout.getHasTitle(), layout);

        for (int drawer : new int[] {60, DRAWER, 220}) growing(drawer);
    }

    /** In a taller window, nothing goes that was there in a shorter one. */
    private static void growing(int drawer) {
        boolean[] before = new boolean[5];
        for (int height = 220; height <= 1000; height++) {
            CameraLayout layout =
                    CameraLayout.Companion.of(412, height, 24, 24, 4f / 3, 1, drawer);
            boolean[] now = {
                layout.getSettingsTop() != null,
                layout.getLensesTop() != null,
                layout.getHasTitle(),
                layout.getZoomTop() != null,
                layout.getExposureTop() != null,
            };
            for (int i = 0; i < now.length; i++) check(now[i] || !before[i], layout);
            before = now;
        }
        for (boolean shown : before) if (!shown) throw new AssertionError(drawer);
    }

    private static void everyHeight() {
        for (float density : new float[] {1, 1.75f, 2.625f, 3.5f})
            for (float ratio : new float[] {4f / 3, 16f / 9})
                for (int width : new int[] {220, 320, 412, 915})
                    for (int[] inset : new int[][] {{0, 0}, {24, 24}, {24, 48}, {52, 48}, {0, 24}})
                        for (int height = 220; height <= 1000; height++)
                            one(width, height, inset[0], inset[1], ratio, density);
    }

    private static void one(
            int width, int height, int top, int bottom, float ratio, float density) {
        int w = px(width, density), h = px(height, density);
        int insetTop = px(top, density), end = h - px(bottom, density);
        CameraLayout layout =
                CameraLayout.Companion.of(
                        w, h, insetTop, h - end, ratio, density, px(DRAWER, density));
        int shutterEnd = layout.getShutterTop() + layout.getShutterHeight();

        // The modes and the shutter row are there, between the system bars and not on each other
        check(layout.getModesTop() + px(MODES, density) <= end, layout);
        check(layout.getShutterTop() >= insetTop && shutterEnd <= layout.getModesTop(), layout);
        // The shutter and the tiles beside it are 76 dp high
        if (height - top - bottom >= MODES + 76)
            check(layout.getShutterHeight() >= px(76, density) - 1, layout);

        Integer settings = layout.getSettingsTop();
        if (settings != null) {
            check(settings >= insetTop, layout);
            check(settings + px(SETTINGS, density) <= layout.getShutterTop(), layout);
        }
        // There is room for the settings in this height, with a few pixels for rounding
        if (height - top - bottom >= SETTINGS + SHUTTER + MODES + 8 + 2)
            check(settings != null, layout);

        int controls = settings != null ? settings : layout.getShutterTop();
        int pictureEnd = layout.getPictureTop() + layout.getPictureHeight();
        check(layout.getPictureWidth() > 0 && layout.getPictureHeight() > 0, layout);
        check(layout.getOverlap() == Math.max(0, pictureEnd - controls), layout);
        inside(layout, controls, insetTop, density);
        check(Math.abs(layout.getPictureWidth() * ratio - layout.getPictureHeight()) <= 1, layout);
    }

    /** What is inside the picture, each with the bounds that it has on the screen. */
    private static void inside(
            CameraLayout layout, int controls, int insetTop, float density) {
        int pictureEnd = layout.getPictureTop() + layout.getPictureHeight();
        // CameraActivity moves the views up by this much
        int end = pictureEnd - layout.getOverlap();
        check(end <= controls, layout);

        int title = layout.getPictureTop() + px(24, density);
        int free = layout.getHasTitle() ? title : insetTop;
        // The title is only there with the lens buttons, and its drawer doesn't cover it
        if (layout.getHasTitle())
            check(layout.getLensesTop() != null && end - px(DRAWER, density) >= title, layout);

        int lenses = end;
        if (layout.getLensesTop() != null) {
            lenses = layout.getLensesTop();
            check(lenses == end - px(11, density) - px(46, density), layout);
            check(lenses >= free, layout);
        }

        if (layout.getZoomTop() != null) {
            int zoom = layout.getZoomTop();
            check(zoom == end - px(62, density) - px(32, density) && zoom >= free, layout);
            check(zoom + px(32, density) <= lenses || layout.getLensesTop() == null, layout);
        }

        if (layout.getExposureTop() != null) {
            check(layout.getExposureTop() >= free, layout);
            check(layout.getExposureTop() + layout.getExposureHeight() <= lenses, layout);
        }
    }

    private static int px(int dp, float density) {
        return Math.round(dp * density);
    }

    private static void check(boolean condition, CameraLayout layout) {
        if (!condition) throw new AssertionError(layout);
    }
}
