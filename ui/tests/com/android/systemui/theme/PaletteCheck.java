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

        // The keyboard draws icons and small hints on its keys. Icons need 3:1 (WCAG 1.4.11).
        // Hints repeat what the symbols page shows and keep the same minimum.
        List<String[]> keys =
                List.of(
                        new String[] {"primary", "surface_container_highest"},
                        new String[] {"on_surface_variant", "surface_container_highest"});

        int count = 0;
        int failed = 0;
        double lowest = Double.MAX_VALUE;
        for (var entry : NamedPalette.BY_SEED.entrySet()) {
            for (boolean dark : new boolean[] {true, false}) {
                for (String[] pair : keys) {
                    double contrast = ColorUtils.calculateContrast(
                            entry.getValue().resolve(pair[0], dark, 0),
                            entry.getValue().resolve(pair[1], dark, 0));
                    count++;
                    if (contrast < 3) {
                        failed++;
                        System.out.printf("%06X %s: %s on keys is %.2f%n", entry.getKey(),
                                dark ? "dark" : "light", pair[0], contrast);
                    }
                }
                // The icon of a filled button while pressed, under the 18% of jos_ripple
                NamedPalette palette = entry.getValue();
                double pressed = ColorUtils.calculateContrast(
                        palette.resolve("on_primary", dark, 0),
                        ColorUtils.blendARGB(palette.resolve("primary", dark, 0),
                                palette.resolve("on_surface", dark, 0), 0.18f));
                count++;
                if (pressed < 3) {
                    failed++;
                    System.out.printf("%06X %s: pressed button is %.2f%n", entry.getKey(),
                            dark ? "dark" : "light", pressed);
                }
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

        // The approved JesusOS colours. Legibility adjustments must not move them.
        NamedPalette purple = NamedPalette.forSeed(0xFFC4A7E7, 0);
        expect(purple, "surface", 0xFF191724);
        expect(purple, "surface_container", 0xFF211E2F);
        expect(purple, "surface_container_highest", 0xFF352F49);
        expect(purple, "on_surface", 0xFFE0DEF4);
        expect(purple, "on_surface_variant", 0xFFAAA5C4);
        expect(purple, "outline_variant", 0xFF6E5A8C);
        expect(purple, "primary", 0xFFC4A7E7);
        expect(purple, "secondary", 0xFFC4A7E7);
        expect(purple, "error", 0xFFEB6F92);
        if (count == 0 || failed > 0) System.exit(1);
    }

    private static void expect(NamedPalette palette, String role, int color) {
        int actual = palette.resolve(role, true, 0);
        if (actual != color) {
            throw new AssertionError(String.format("%s is %08X, not %08X", role, actual, color));
        }
    }
}
