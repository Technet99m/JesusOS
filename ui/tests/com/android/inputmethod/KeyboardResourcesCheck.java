/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.inputmethod;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** Check the patched keyboard: its colours, default theme, Ukrainian rows and bottom row. */
public final class KeyboardResourcesCheck {
    private static final Map<String, String> ROLES =
            Map.of(
                    "keyboard_background_jesusos", "surface_container",
                    "key_background_jesusos", "surface_container_highest",
                    "key_text_color_jesusos", "on_surface",
                    "key_hint_color_jesusos", "on_surface_variant",
                    "key_icon_color_jesusos", "primary",
                    "key_action_content_color_jesusos", "on_primary");

    public static void main(String[] args) throws Exception {
        Path java = Path.of(args[0], "packages/inputmethods/LatinIME/java");
        Path res = java.resolve("res");
        for (var mode : Map.of("values", "light", "values-night", "dark").entrySet()) {
            Path colors = res.resolve(mode.getKey() + "/themes-jesusos-colors.xml");
            for (var role : ROLES.entrySet()) {
                expect(
                        List.of("@android:color/system_" + role.getValue() + "_" + mode.getValue()),
                        read(colors, "//color[@name='" + role.getKey() + "']/text()"));
            }
        }

        // KeyboardTheme, the settings list and both enums must agree on the theme's number.
        String theme =
                Files.readString(
                        java.resolve("src/com/android/inputmethod/keyboard/KeyboardTheme.java"));
        if (!theme.contains("THEME_ID_JESUSOS = 8;")) throw new AssertionError("Theme id");
        expect(List.of("8", "8"), read(res.resolve("values/attrs.xml"), "//enum[@name='JesusOS']/@value"));
        Path themes = res.resolve("values/keyboard-themes.xml");
        expect(List.of("8"), read(themes, "//integer-array[@name='keyboard_theme_ids']/item[1]/text()"));
        expect(
                List.of("@string/keyboard_theme_jesusos"),
                read(themes, "//string-array[@name='keyboard_theme_names']/item[1]/text()"));

        // Every Enter style that depends on the theme must know it, or the keyboard won't load.
        for (String file : List.of("xml", "xml-sw600dp")) {
            int count =
                    read(
                                    res.resolve(file + "/key_styles_enter.xml"),
                                    "//case[contains(@*[local-name()='keyboardTheme'], 'JesusOS')]/*/@*[local-name()='styleName']")
                            .size();
            if (count == 0) throw new AssertionError("No Enter style in " + file);
        }

        String uk = "//case[@*[local-name()='languageCode']='uk']";
        String key = "//Key/@*[local-name()='keySpec']";
        expect(List.of("\u0457"), read(res.resolve("xml/rows_east_slavic.xml"), uk + key));
        expect(
                List.of("!text/morekeys_cyrillic_ghe,%"),
                read(
                        res.resolve("xml/rowkeys_east_slavic1.xml"),
                        uk + "//Key/@*[local-name()='moreKeys']"));

        // The globe comes first, right after the comma, whenever there is a second language.
        String globe = "//case[@*[local-name()='languageSwitchKeyEnabled']='true']/Key[1]";
        for (String style :
                read(
                        res.resolve("xml/key_space_5kw.xml"),
                        globe + "/@*[local-name()='keyStyle']")) {
            expect(List.of("languageSwitchKeyStyle"), List.of(style));
        }
        System.out.println("Keyboard colours, theme, Ukrainian rows and globe passed");
    }

    private static void expect(List<String> expected, List<String> actual) {
        if (!expected.equals(actual)) throw new AssertionError(actual + ", not " + expected);
    }

    private static List<String> read(Path xml, String query) throws Exception {
        XPath xpath = XPathFactory.newInstance().newXPath();
        NodeList nodes =
                (NodeList)
                        xpath.evaluate(
                                query,
                                new InputSource(xml.toUri().toString()),
                                XPathConstants.NODESET);
        List<String> values = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) values.add(nodes.item(i).getNodeValue().trim());
        return values;
    }
}
