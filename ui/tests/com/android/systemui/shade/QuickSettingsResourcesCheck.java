/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shade;

import java.nio.file.Path;
import java.util.List;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;
import org.xml.sax.InputSource;

/** Check the actual patched resources, including both internet-tile configurations. */
public final class QuickSettingsResourcesCheck {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path defaults =
                root.resolve(
                        "lineage-sdk/packages/LineageSettingsProvider/res/values/defaults.xml");
        Path preferences =
                root.resolve("packages/apps/LineageParts/res/xml/status_bar_settings.xml");
        String right = String.valueOf(QuickPulldown.RIGHT);
        if (!read(defaults, "/resources/integer[@name='def_qs_quick_pulldown']").equals(right)
                || !read(
                                preferences,
                                "//*[@*[local-name()='key']='qs_quick_pulldown']/@*[local-name()='defaultValue']")
                        .equals(right)) {
            throw new AssertionError("Quick pulldown defaults must agree on Right");
        }

        Path config = root.resolve("frameworks/base/packages/SystemUI/res/values/config.xml");
        List<String> stock = tiles(config, "quick_settings_tiles_stock");
        for (String suffix : List.of("", "_split")) {
            List<String> order = tiles(config, "quick_settings_tiles_default" + suffix);
            if (!stock.containsAll(order) || order.stream().distinct().count() != order.size()) {
                throw new AssertionError("Unknown or repeated tile in " + order);
            }
            if (!order.subList(0, 10)
                    .containsAll(
                            List.of(
                                    "bt",
                                    "rotation",
                                    "airplane",
                                    "battery",
                                    "dark",
                                    "screenrecord"))) {
                throw new AssertionError("Missing controls in the first three rows of " + order);
            }
        }
        System.out.println("Quick Settings defaults and tile inventory passed");
    }

    private static List<String> tiles(Path config, String key) throws Exception {
        return List.of(read(config, "/resources/string[@name='" + key + "']").split(","));
    }

    private static String read(Path xml, String query) throws Exception {
        XPath xpath = XPathFactory.newInstance().newXPath();
        return xpath.evaluate(query, new InputSource(xml.toUri().toString())).trim();
    }
}
