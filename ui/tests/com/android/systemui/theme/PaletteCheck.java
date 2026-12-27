/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.theme;

import com.android.internal.graphics.ColorUtils;

import java.util.ArrayList;
import java.util.List;

/** Checks that text in every preset meets WCAG AA on each surface it is drawn on. */
public final class PaletteCheck {
    private static final String[] SURFACES = {"surface", "surface_dim",
            "surface_container_lowest", "surface_container_low", "surface_container",
            "surface_container_high"};
    private static final String[] ACCENTS = {"primary", "secondary", "tertiary", "error"};

    public static void main(String[] args) {
        List<String[]> pairs = new ArrayList<>();
        for (String surface : SURFACES) {
            pairs.add(new String[] {"on_surface", surface});
            pairs.add(new String[] {"on_surface_variant", surface});
            for (String accent : ACCENTS) pairs.add(new String[] {accent, surface});
        }
        pairs.add(new String[] {"on_surface", "surface_container_highest"});
        for (String accent : ACCENTS) {
            pairs.add(new String[] {"on_" + accent, accent});
            pairs.add(new String[] {"on_" + accent + "_container", accent + "_container"});
        }

        int count = 0;
        int failed = 0;
        double lowest = Double.MAX_VALUE;
        for (var entry : NamedPalette.BY_SEED.entrySet()) {
            for (boolean dark : new boolean[] {true, false}) {
                for (String[] pair : pairs) {
                    double contrast = ColorUtils.calculateContrast(
                            entry.getValue().resolve(pair[0], dark, 0),
                            entry.getValue().resolve(pair[1], dark, 0));
                    count++;
                    lowest = Math.min(lowest, contrast);
                    if (contrast < NamedPalette.TEXT_CONTRAST) {
                        failed++;
                        System.out.printf("%06X %s: %s on %s is %.2f%n", entry.getKey(),
                                dark ? "dark" : "light", pair[0], pair[1], contrast);
                    }
                }
            }
        }
        System.out.printf("%d pairs, %d below %.1f, lowest %.2f%n", count, failed,
                NamedPalette.TEXT_CONTRAST, lowest);

        if (NamedPalette.forSeed(0xFFC4A7E7, 0) == null) throw new AssertionError("preset");
        if (NamedPalette.forSeed(0xFF123456, 0) != null) throw new AssertionError("other seed");
        if (NamedPalette.forSeed(0xFFC4A7E7, 0.5) != null) throw new AssertionError("contrast");
        if (count == 0 || failed > 0) System.exit(1);
    }
}
