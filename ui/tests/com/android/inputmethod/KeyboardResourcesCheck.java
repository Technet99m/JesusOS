/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.inputmethod;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** Check the patched keyboard: its colours, default theme, prompt, Ukrainian rows and bottom row. */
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
        Path styles = res.resolve("values/themes-jesusos.xml");
        for (var mode : Map.of("values", "light", "values-night", "dark").entrySet()) {
            Path colors = res.resolve(mode.getKey() + "/themes-jesusos-colors.xml");
            for (var role : ROLES.entrySet()) {
                expect(
                        List.of("@android:color/system_" + role.getValue() + "_" + mode.getValue()),
                        read(colors, "//color[@name='" + role.getKey() + "']/text()"));
            }
        }

        // The settings list offers the theme under the number that the keyboard's styles use.
        List<String> ids = read(res.resolve("values/attrs.xml"), "//enum[@name='JesusOS']/@value");
        expect(2, ids.size());
        expect(1L, ids.stream().distinct().count());
        Path themes = res.resolve("values/keyboard-themes.xml");
        int entry =
                read(themes, "//string-array[@name='keyboard_theme_names']/item/text()")
                        .indexOf("@string/keyboard_theme_jesusos");
        expect(
                ids.get(0),
                read(themes, "//integer-array[@name='keyboard_theme_ids']/item/text()").get(entry));
        expect(List.of("JesusOS"), read(styles, "//item[@name='themeId']/text()"));

        // Every Enter style that depends on the theme must know it, or the keyboard won't load.
        for (String file : List.of("xml", "xml-sw600dp")) {
            int count =
                    read(
                                    res.resolve(file + "/key_styles_enter.xml"),
                                    "//case[contains(@*[local-name()='keyboardTheme'], 'JesusOS')]/*/@*[local-name()='styleName']")
                            .size();
            if (count == 0) throw new AssertionError("No Enter style in " + file);
        }

        // The strip has a fixed height, so a prompt that grows with the text size gets cut off.
        Path strip = res.resolve("layout/suggestions_strip.xml");
        String title = "//TextView[@*[local-name()='id']='@+id/important_notice_title']";
        expect(List.of("16dp"), read(strip, title + "/@*[local-name()='textSize']"));
        expect(List.of("6dp"), read(strip, title + "/@*[local-name()='padding']"));

        String uk = "//case[@*[local-name()='languageCode']='uk']";
        String key = "//Key/@*[local-name()='keySpec']";
        expect(List.of("\u0457"), read(res.resolve("xml/rows_east_slavic.xml"), uk + key));
        expect(
                List.of("!text/morekeys_cyrillic_ghe,%"),
                read(
                        res.resolve("xml/rowkeys_east_slavic1.xml"),
                        uk + "//Key/@*[local-name()='moreKeys']"));

        // With a second language, the globe and space are there with and without the emoji key,
        // in this order and always half as wide as the screen.
        Path space = res.resolve("xml/key_space_5kw.xml");
        // A few scripts have rows of their own, with a joiner key.
        String globe =
                "//case[@*[local-name()='languageSwitchKeyEnabled']='true']"
                        + "[not(@*[local-name()='keyboardLayoutSet'])]";
        String emoji = "[@*[local-name()='emojiKeyEnabled']='true']";
        String keys = "/Key/@*[local-name()='keyStyle']";
        String width = "/Key/@*[local-name()='keyWidth']";
        expect(2, count(space, globe));
        expect(1, count(space, globe + emoji));
        expect(
                List.of("languageSwitchKeyStyle", "emojiKeyStyle", "spaceKeyStyle"),
                read(space, globe + emoji + keys));
        expect(List.of("30%p"), read(space, globe + emoji + width));
        String noEmoji = "[not(@*[local-name()='emojiKeyEnabled'])]";
        expect(
                List.of("languageSwitchKeyStyle", "spaceKeyStyle"),
                read(space, globe + noEmoji + keys));
        expect(List.of("40%p"), read(space, globe + noEmoji + width));
        System.out.println("Keyboard colours, theme, prompt, Ukrainian rows and globe passed");
    }

    private static int count(Path xml, String query) throws Exception {
        XPath xpath = XPathFactory.newInstance().newXPath();
        String count = xpath.evaluate("count(" + query + ")", new InputSource(xml.toUri().toString()));
        return Integer.parseInt(count);
    }

    private static void expect(Object expected, Object actual) {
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
