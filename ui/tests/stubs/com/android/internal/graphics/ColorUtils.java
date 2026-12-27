/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.graphics;

/** The platform formulas for opaque colours, so the palettes can be checked without a build. */
public final class ColorUtils {
    private static double linear(int channel) {
        double s = channel / 255.0;
        return s < 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    public static double calculateLuminance(int color) {
        return 0.2126 * linear(color >> 16 & 255) + 0.7152 * linear(color >> 8 & 255)
                + 0.0722 * linear(color & 255);
    }

    public static double calculateContrast(int foreground, int background) {
        double a = calculateLuminance(foreground) + 0.05;
        double b = calculateLuminance(background) + 0.05;
        return Math.max(a, b) / Math.min(a, b);
    }

    public static int blendARGB(int from, int to, float ratio) {
        int out = 0xFF000000;
        for (int shift = 0; shift < 24; shift += 8) {
            out |= (int) ((from >> shift & 255) * (1 - ratio) + (to >> shift & 255) * ratio)
                    << shift;
        }
        return out;
    }
}
