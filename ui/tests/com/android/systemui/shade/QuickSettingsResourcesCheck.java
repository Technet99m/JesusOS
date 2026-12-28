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
        checkLandscapeGrid(config.getParent().getParent());
        System.out.println("Quick Settings defaults, tile inventory and landscape fit passed");
    }

    private static void checkLandscapeGrid(Path res) throws Exception {
        // On the 1280x720 phone at 2 px/dp the scrolling panel spans y=64..552.
        // Leave both tile rows, the complete edit button and the scroll padding in view.
        int available = (552 - 64) / 2;
        int editBar = 48;
        int scrollPadding = 8;
        Path land = res.resolve("values-land/dimens.xml");
        Path shade = res.resolve("values/shade_dimens.xml");
        int target = dp(shade, "common_tile_default_toggle_target_size");
        int tile = dp(land, "common_tile_default_tile_height");
        int slider =
                dp(shade, "overlay_qs_layout_brightness_thumb_height")
                        + 2 * dp(shade, "overlay_qs_layout_brightness_vertical_padding");
        int content =
                dp(land, "qs_panel_padding_top")
                        + dp(land, "overlay_qs_layout_vertical_padding")
                        + slider
                        + 2 * (dp(land, "qs_tile_margin_vertical") + tile)
                        + editBar
                        + scrollPadding;
        if (target < 48 || tile < target || content > available) {
            throw new AssertionError("Landscape controls do not fit: " + content + "dp");
        }
    }

    private static int dp(Path file, String key) throws Exception {
        String value = read(file, "/resources/dimen[@name='" + key + "']");
        if (!value.endsWith("dp")) throw new AssertionError(key + " must be in dp");
        return Integer.parseInt(value.substring(0, value.length() - 2));
    }

    private static List<String> tiles(Path config, String key) throws Exception {
        return List.of(read(config, "/resources/string[@name='" + key + "']").split(","));
    }

    private static String read(Path xml, String query) throws Exception {
        XPath xpath = XPathFactory.newInstance().newXPath();
        return xpath.evaluate(query, new InputSource(xml.toUri().toString())).trim();
    }
}
