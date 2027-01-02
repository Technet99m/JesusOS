/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.settings.homepage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** The groups and rows of the Settings main screen, and that every stock entry is still there. */
public final class HomeScreenCheck {
    public static void main(String[] args) throws Exception {
        accents();
        Path app = Path.of(args[0], "packages/apps/Settings");

        // Group key -> rows in the order on screen. Other apps add rows by these group keys.
        var expected = Map.of(
                "top_level_connectivity_category", List.of("network", "connected_devices"),
                "top_level_personalize_category",
                List.of("display", "wallpaper", "sound", "notifications", "communal"),
                "top_level_system_info_category", List.of("apps", "battery", "storage", "support"),
                "top_level_security_privacy_category",
                List.of("safety_center", "security", "privacy", "location", "supervision",
                        "system"));
        var home = read(app, "jesus_top_level_settings");
        var groups = home.getElementsByTagName("PreferenceCategory");
        same(expected.size(), groups.getLength(), "group count");
        String controllers =
                Files.readString(
                        app.resolve(
                                "src/com/android/settings/homepage/HomeValueControllers.kt"));
        for (int i = 0; i < groups.getLength(); i++) {
            var group = (Element) groups.item(i);
            if (group.hasAttribute("android:layout")) {
                throw new AssertionError("The theme's layout wins over android:layout");
            }
            var rows = new ArrayList<String>();
            int last = Integer.MIN_VALUE;
            for (var row : rows(group)) {
                rows.add(row.getAttribute("android:key").replace("top_level_", ""));
                int order = Integer.parseInt(row.getAttribute("android:order"));
                if (order <= last) throw new AssertionError("Order of " + rows);
                last = order;
                String controller = row.getAttribute("settings:controller");
                String own = "com.android.settings.homepage.";
                if (controller.startsWith(own)
                        && !controllers.contains(
                                "\nclass " + controller.substring(own.length()) + "(")) {
                    throw new AssertionError("Missing " + controller);
                }
            }
            same(expected.get(group.getAttribute("android:key")), rows, "rows");
        }

        // Entries with no place on the main screen open from these pages.
        var system = keys(read(app, "system_dashboard_fragment"));
        for (String key : List.of("about_device", "accessibility", "accounts",
                "accounts_and_backup", "emergency")) {
            if (!system.contains("top_level_" + key)) throw new AssertionError("Lost " + key);
        }
        // They are filled with the colour of the page, and only the main screen tints its icons.
        for (String icon : List.of("drawable/ic_settings_about_device",
                "drawable-sw600dp/ic_settings_about_device", "drawable/ic_settings_accessibility",
                "drawable/ic_settings_accounts", "drawable/ic_settings_emergency")) {
            same("?android:attr/colorControlNormal",
                    read(app, "../" + icon).getAttribute("android:tint"), icon);
        }
        if (!keys(read(app, "configure_notification_settings"))
                .contains("top_level_priority_modes")) {
            throw new AssertionError("Lost modes");
        }

        // A recreated page restores its list in super.onCreate, so the theme has to come first.
        String activity =
                Files.readString(
                        app.resolve(
                                "src/com/android/settings/homepage/SettingsHomepageActivity.java"));
        int start = activity.indexOf("void onCreate(Bundle savedInstanceState)");
        int theme = activity.indexOf("setTheme(R.style.Theme_Settings_Home_Expressive)", start);
        int restore = activity.indexOf("super.onCreate(savedInstanceState)", start);
        if (start < 0 || theme < 0 || theme > restore) {
            throw new AssertionError("Theme after the list");
        }
        internet(read(app, "network_provider_settings"));
        System.out.println("Settings main screen and Internet page passed");
    }

    /** The code finds rows by key, and a second row with the same key would never update. */
    private static void internet(Element screen) {
        var keys = keys(screen);
        keys.removeIf(String::isEmpty);
        same(keys.size(), new HashSet<>(keys).size(), "unique keys");
        var groups = Map.of(
                "wifi_category", List.of("main_toggle_wifi", "access_points"),
                "mobile_category",
                List.of("main_toggle_mobile_data", "provider_model_mobile_network",
                        "mobile_data_usage"),
                "internet_more_category",
                List.of("tether_settings", "airplane_mode_on", "vpn_settings",
                        "all_network_settings"));
        int found = 0;
        for (var group : rows(screen)) {
            var expected = groups.get(group.getAttribute("android:key"));
            if (expected == null) continue;
            found++;
            same(expected, rows(group).stream().map(row -> row.getAttribute("android:key")).toList(),
                    "Internet rows");
        }
        same(groups.size(), found, "Internet groups");

        // The theme's layout wins over android:layout.
        var nested = new HashSet<String>();
        var categories = screen.getElementsByTagName("PreferenceCategory");
        for (int i = 0; i < categories.getLength(); i++) {
            var category = (Element) categories.item(i);
            if (category.hasAttribute("android:layout")) {
                throw new AssertionError("The theme's layout wins over android:layout");
            }
            if (category.getAttribute("settings:layout").equals("@layout/jesus_nested_category")) {
                nested.add(category.getAttribute("android:key"));
            }
        }
        same(Set.of("access_points", "provider_model_mobile_network"), nested,
                "nested categories");
    }

    private static void accents() {
        // The six presets
        same(Accent.PURPLE, Accent.of(0xffc4a7e7), "Rosé Pine");
        same(Accent.PURPLE, Accent.of(0xffcba6f7), "Catppuccin");
        same(Accent.BLUE, Accent.of(0xff7aa2f7), "Tokyo Night");
        same(Accent.YELLOW, Accent.of(0xfffabd2f), "Gruvbox");
        same(Accent.TEAL, Accent.of(0xff88c0d0), "Nord");
        same(Accent.GREEN, Accent.of(0xffa7c080), "Everforest");
        // The edges
        same(Accent.GREY, Accent.of(0xff808488), "grey");
        same(Accent.GREY, Accent.of(0xffffffff), "white");
        same(Accent.RED, Accent.of(0xffff0000), "red");
        same(Accent.RED, Accent.of(0xffff0020), "red below 360°");
        same(Accent.ORANGE, Accent.of(0xffffb088), "orange");
        same(Accent.PINK, Accent.of(0xffff66cc), "pink");
    }

    private static Element read(Path app, String name) throws Exception {
        return DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(app.resolve("res/xml/" + name + ".xml").toFile())
                .getDocumentElement();
    }

    private static List<Element> rows(Element group) {
        var rows = new ArrayList<Element>();
        for (var node = group.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element row) rows.add(row);
        }
        return rows;
    }

    private static List<String> keys(Element screen) {
        var keys = new ArrayList<String>();
        var all = screen.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            keys.add(((Element) all.item(i)).getAttribute("android:key"));
        }
        return keys;
    }

    private static void same(Object expected, Object actual, String what) {
        if (!expected.equals(actual)) {
            throw new AssertionError(what + ": expected " + expected + ", got " + actual);
        }
    }
}
