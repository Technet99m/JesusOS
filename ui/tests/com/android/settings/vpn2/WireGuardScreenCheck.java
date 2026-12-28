/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.settings.vpn2;

import java.nio.file.Path;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Check the VPN screen consumed by Settings, including the two dynamic stock groups. */
public final class WireGuardScreenCheck {
    public static void main(String[] args) throws Exception {
        var resources = Path.of(args[0], "packages/apps/Settings/res");
        var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        var root =
                xml.parse(resources.resolve("xml/vpn_settings2.xml").toFile()).getDocumentElement();
        var groups = root.getElementsByTagName("PreferenceCategory");
        for (String key : List.of("wireguard_group", "advanced_vpn_group", "vpn_group")) {
            Element group = null;
            for (int i = 0; i < groups.getLength(); i++) {
                Element candidate = (Element) groups.item(i);
                if (key.equals(candidate.getAttribute("android:key"))) {
                    if (group != null) throw new AssertionError("Duplicate group " + key);
                    group = candidate;
                }
            }
            if (group == null || group.getParentNode() != root) {
                throw new AssertionError("Missing top-level VPN group " + key);
            }
            if (!key.equals("wireguard_group")) continue;
            if (!"false".equals(group.getAttribute("android:enabled"))
                    || group.getElementsByTagName("intent").getLength() != 0) {
                throw new AssertionError("Only the verified manager may enable and launch actions");
            }
            var rows = group.getElementsByTagName("Preference");
            var expected = List.of("wireguard_manage", "wireguard_file", "wireguard_qr");
            if (rows.getLength() != expected.size())
                throw new AssertionError("WireGuard row count");
            for (int i = 0; i < rows.getLength(); i++) {
                Element row = (Element) rows.item(i);
                String name = expected.get(i);
                if (!name.equals(row.getAttribute("android:key"))
                        || !("@string/" + name).equals(row.getAttribute("android:title"))) {
                    throw new AssertionError("Missing WireGuard control " + name);
                }
            }
        }
        System.out.println("WireGuard actions and stock VPN groups passed");
    }
}
