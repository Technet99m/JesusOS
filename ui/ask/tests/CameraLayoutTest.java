/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.aperture.models;

/** The camera's controls in windows of every height, without a device. */
public final class CameraLayoutTest {
    private static final int SETTINGS = 62, SHUTTER = 88, MODES = 56;

    public static void main(String[] args) {
        phone();
        everyHeight();
        System.out.println("CameraLayoutTest passed");
    }

    /** Nothing covers the picture on a phone, and the frame is as wide as it can be. */
    private static void phone() {
        CameraLayout layout = CameraLayout.Companion.of(412, 915, 24, 24, 4f / 3, 1);
        check(layout.getPictureWidth() == 380 && layout.getPictureHeight() == 507, layout);
        check(layout.getPictureTop() == 52 && layout.getOverlap() == 0, layout);
        check(layout.getSettingsTop() == 52 + 507 && layout.getHasTitle(), layout);
        check(layout.getModesTop() == 915 - 24 - 8 - MODES, layout);
        // As much space above the shutter as below it
        int above = layout.getShutterTop() - layout.getSettingsTop() - SETTINGS;
        int below = layout.getModesTop() - layout.getShutterTop() - SHUTTER;
        check(above >= 0 && Math.abs(above - below) <= 1, layout);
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
                CameraLayout.Companion.of(w, h, insetTop, h - end, ratio, density);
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
        int titleEnd = layout.getPictureTop() + px(24, density);
        check(!layout.getHasTitle() || controls >= titleEnd, layout);
        check(Math.abs(layout.getPictureWidth() * ratio - layout.getPictureHeight()) <= 1, layout);
    }

    private static int px(int dp, float density) {
        return Math.round(dp * density);
    }

    private static void check(boolean condition, CameraLayout layout) {
        if (!condition) throw new AssertionError(layout);
    }
}
