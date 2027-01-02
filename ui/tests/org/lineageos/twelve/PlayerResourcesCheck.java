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
                expectMono(systemFonts, family, weight.equals("medium") ? "500" : "400");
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

        // A plain text view that names no style or font falls back to Roboto.
        String unstyled = "//*[self::TextView or self::EditText][not(@style)]"
                + "[not(@*[local-name()='textAppearance' or local-name()='fontFamily'])]";
        try (var files = Files.walk(res)) {
            for (Path file : files.filter(f -> f.getParent().getFileName().toString()
                    .startsWith("layout") && f.toString().endsWith(".xml")).toList()) {
                // The home screen widget keeps its stock look.
                if (file.endsWith("app_widget_now_playing.xml")) continue;
                expect("0", read(file, "count(" + unstyled + ")"), file);
            }
        }
        // Settings headers, the rename field and search take their fonts from library defaults.
        expect("?attr/textAppearanceTitleSmall",
                read(res.resolve("values/themes_settingslib.xml"),
                        "//style[@name='Theme.SettingsLib.PreferenceTheme']"
                                + "/item[@name='preferenceCategoryTitleTextAppearance']"));
        expectMono(systemFonts, read(res.resolve("layout/alert_dialog_edit_text.xml"),
                "//EditText/@*[local-name()='fontFamily']"), "400");
        expect("@style/JesusSearchText", read(res.resolve("layout/main_search_view.xml"),
                "/*/@*[local-name()='textAppearance']"));
        expectMono(systemFonts, read(res.resolve("values/jesus_fonts.xml"),
                "//style[@name='JesusSearchText']/item[@name='android:fontFamily']"), "400");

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

    private static void expectMono(Path systemFonts, String family, String weight)
            throws Exception {
        String font = "//family[@name='" + family + "']/font";
        expect("JetBrainsMono.ttf", read(systemFonts, font), family);
        expect(weight, read(systemFonts, font + "/@weight"), family);
    }

    private static void expect(String expected, String actual, Object where) {
        if (!expected.equals(actual)) {
            throw new AssertionError(where + ": " + actual + ", not " + expected);
        }
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(actual + ", not " + expected);
    }
}
