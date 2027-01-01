/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.twelve;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.xml.xpath.XPathFactory;
import org.xml.sax.InputSource;

/** Check the patched music app: its fonts, and that play and pause is the one filled tile. */
public final class PlayerResourcesCheck {
    public static void main(String[] args) throws Exception {
        Path res = Path.of(args[0], "packages/apps/Twelve/app/src/main/res");

        // Material's text styles must name a font that the system maps to JetBrains Mono.
        Path systemFonts =
                Path.of(args[0], "packages/overlays/Lineage/fonts/etc/fonts_customization.xml");
        for (String role : List.of("brand", "plain")) {
            for (String weight : List.of("regular", "medium")) {
                String name = "m3_ref_typeface_" + role + "_" + weight;
                String family = read(res.resolve("values/jesus_fonts.xml"),
                        "//string[@name='" + name + "']");
                String font = "//family[@name='" + family + "']/font";
                expect("JetBrainsMono.ttf", read(systemFonts, font));
                expect(weight.equals("medium") ? "500" : "400",
                        read(systemFonts, font + "/@weight"));
            }
        }
        try (var files = Files.walk(res)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".xml")).toList()) {
                if (Files.readString(file).contains(">sans-serif")
                        || Files.readString(file).contains("\"sans-serif")) {
                    throw new AssertionError(file + " asks for Roboto");
                }
            }
        }

        Path controls = res.resolve("layout/now_playing_media_controls.xml");
        String tile = "@style/JesusPlayer.Tile";
        expect(tile, style(controls, "previousTrackMaterialButton"));
        expect(tile + ".Primary", style(controls, "playPauseMaterialButton"));
        expect(tile, style(controls, "nextTrackMaterialButton"));
        expect("@drawable/jos_button_secondary", item(res, "JesusPlayer.Tile", "background"));
        expect("@drawable/jos_button_primary", item(res, "JesusPlayer.Tile.Primary", "background"));
        expect("@color/jesus_player_tile", item(res, "JesusPlayer.Tile", "tint"));
        expect("@color/jesus_player_tile_primary", item(res, "JesusPlayer.Tile.Primary", "tint"));
        // PaletteCheck has the contrast of these pairs in every preset, light and dark.
        expect("@color/jos_accent", tint(res, "jesus_player_tile", ""));
        expect("@color/jos_on_accent", tint(res, "jesus_player_tile_primary", ""));
        expect("@color/jos_text_muted", tint(res, "jesus_player_tile", "false"));
        expect("@color/jos_text_muted", tint(res, "jesus_player_tile_primary", "false"));
        System.out.println("Music fonts and filled play tile passed");
    }

    private static String style(Path layout, String id) throws Exception {
        return read(layout, "//*[@*[local-name()='id']='@+id/" + id + "']/@style");
    }

    private static String item(Path res, String style, String name) throws Exception {
        return read(res.resolve("values/jesus_player.xml"),
                "//style[@name='" + style + "']/item[@name='android:" + name + "']");
    }

    private static String tint(Path res, String color, String enabled) throws Exception {
        return read(res.resolve("color/" + color + ".xml"),
                "//item[string(@*[local-name()='state_enabled'])='" + enabled
                        + "']/@*[local-name()='color']");
    }

    private static String read(Path xml, String query) throws Exception {
        return XPathFactory.newInstance().newXPath()
                .evaluate(query, new InputSource(xml.toUri().toString())).trim();
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(actual + ", not " + expected);
    }
}
