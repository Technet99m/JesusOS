# SPDX-FileCopyrightText: The JesusOS Project
# SPDX-License-Identifier: Apache-2.0
"""Generate compile-time product overlays from the platform's own translations."""

import json
import re
import sys
from pathlib import Path
from xml.dom import Node, minidom

SDK = "lineage-sdk/lineage/res/res"
PROVIDER = "lineage-sdk/packages/LineageSettingsProvider/res"
PARTS = "packages/apps/LineageParts/res"
SETUP = "packages/apps/SetupWizard/app/src/main/res"
UPDATER = "packages/apps/Updater/app/src/main/res"
DIALER = "packages/apps/Dialer/java/com/android/dialer/helplines/res"

# Only display strings. In particular, statistics consent names the real recipient,
# and Settings' legal entry links to that project's terms.
LABELS = {
    SDK: {
        "lineageos_system_label",
        "lineage_api_level",
        "lineage_updates",
        "lineage_version",
        "permdesc_useHardwareFramework",
        "permlab_writeSettings",
        "permdesc_writeSettings",
        "permlab_writeSecureSettings",
        "permdesc_writeSecureSettings",
    },
    PROVIDER: {"app_name"},
    PARTS: {
        "lineageparts_title",
        "anonymous_statistics_title",
        "trust_feature_security_patches_explain",
    },
    SETUP: {
        "setup_services",
        "update_recovery_title",
        "update_recovery_description",
        "update_recovery_setting",
    },
    UPDATER: {"list_build_version", "list_build_version_date"},
}
# Includes Swedish possessive, Slovak typo, Persian and both Bengali spellings.
BRAND = re.compile(
    r"Lineage(?:[ -]?OS|s\b)?|Lienage|لاینیج|لینیِج اواِس|লিনিয়েজ|লিনিয়েজ", re.IGNORECASE
)

PROJECT = "github.com/Technet99m/JesusOS"
HELP = f"https://{PROJECT}#oneplus-8-pro"
LINKS = {
    DIALER: {"helplines_contact_url": PROJECT + "#oneplus-8-pro"},
    UPDATER: {
        "menu_changelog_url": f"https://{PROJECT}/commits/main/",
        "menu_downloads_url": HELP,
        "blocked_update_info_url": HELP,
        "report_issue_url": HELP,
        "header_download_url": PROJECT,
    },
}


def strings(source, output, module):
    labels = LABELS.get(module, set())
    links = LINKS.get(module, {})
    missing = set(links)
    for file in sorted((source / module).glob("values*/*.xml")):
        if file.name not in ("strings.xml", "config.xml"):
            continue
        # Keep original license headers, namespaces, escaping, spans and XLIFF.
        doc = minidom.parse(str(file))
        root = doc.documentElement
        changes = []
        for item in list(root.childNodes):
            if item.nodeName == "string":
                key = item.getAttribute("name")
                # The default strings are patched at source. AAPT2 generates weak
                # pseudo-locales there that overlays cannot reliably override.
                if key in labels and file.parent.name != "values":
                    before = item.toxml()
                    for child in item.childNodes:
                        if child.nodeType == Node.TEXT_NODE:
                            child.data = BRAND.sub("JesusOS", child.data)
                    if item.toxml() != before:
                        changes.append(item)
                elif key in links:
                    while item.firstChild:
                        item.removeChild(item.firstChild)
                    item.appendChild(doc.createTextNode(links[key]))
                    changes.append(item)
            root.removeChild(item)
        if not changes:
            continue
        root.appendChild(doc.createComment(" Modified for JesusOS "))
        for item in changes:
            if file.parent.name == "values":
                missing.discard(item.getAttribute("name"))
            root.appendChild(doc.createTextNode("\n    "))
            root.appendChild(item)
        root.appendChild(doc.createTextNode("\n"))
        target = output / file.relative_to(source)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(doc.toxml(encoding="utf-8"))
    if missing:
        sys.exit(f"Missing or changed branding inputs in {module}: {sorted(missing)}")


def marks(source, output):
    # Use the widget's pixel cross, centered in each original viewport. Keep a
    # safe inset for adaptive icons and the wide aspect ratio of the wizard.
    logo = Path(__file__).parents[1] / "vendor/fetch/res/drawable/logo.xml"
    vector = minidom.parse(str(logo))
    source_width = float(vector.documentElement.getAttribute("android:viewportWidth"))
    source_height = float(vector.documentElement.getAttribute("android:viewportHeight"))
    mark = vector.getElementsByTagName("path")[0]
    for module, name, width, height, size, color in [
        (SDK, "ic_launcher_lineageos", 24, 24, 21, "#735594"),
        (SDK, "ic_launcher_foreground", 108, 108, 52, "#735594"),
        (SETUP, "ic_launcher_foreground", 108, 108, 52, "#735594"),
        (SETUP, "logo", 512, 260, 168, "#9471B8"),
        (PARTS, "logo_lineage", 512, 256, 208, "#FFFFFF"),
        (PARTS, "platlogo_lineage", 257, 256, 190, "#C4A7E7"),
        (UPDATER, "lineage_mark_tight", 300, 120, 120, "#FFFFFF"),
    ]:
        folder = "drawable-nodpi" if name == "platlogo_lineage" else "drawable"
        relative = Path(module, folder, name + ".xml")
        if not (source / relative).is_file():
            sys.exit(f"Missing logo: {relative}")
        scale = size / source_height
        mark.setAttribute("android:fillColor", color)
        target = output / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(f'''<?xml version="1.0" encoding="utf-8"?>
<!-- SPDX-FileCopyrightText: The JesusOS Project
     SPDX-License-Identifier: Apache-2.0 -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{width}dp" android:height="{height}dp"
    android:viewportWidth="{width}" android:viewportHeight="{height}">
    <group android:scaleX="{scale}" android:scaleY="{scale}"
        android:translateX="{(width - source_width * scale) / 2}" android:translateY="{(height - size) / 2}">
        {mark.toxml()}
    </group>
</vector>
''')

    # Reuse the welcome animation's timing and transforms, replacing its paths.
    relative = Path(SETUP, "raw/lottie_welcome.json")
    animation = json.loads((source / relative).read_text())
    (layer,) = animation["layers"]
    animation["nm"] = "JesusOS"
    animation["meta"] = {
        "author": "The LineageOS Project, modified by the JesusOS Project",
        "license": "Apache-2.0",
    }
    layer["shapes"] = [
        {
            "ty": "rc",
            "p": {"k": [256 + (x - 3.5) * 15, 128 + (y - 5.5) * 15]},
            "s": {"k": [12, 12]},
            "r": {"k": 0},
        }
        for x in range(8)
        for y in range(12)
        if x in (3, 4) or y in (3, 4)
    ] + [{"ty": "fl", "c": {"k": [0.58, 0.44, 0.72, 1]}, "o": {"k": 100}, "r": 1}]
    target = output / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(animation) + "\n")


if __name__ == "__main__":
    platform, destination = map(Path, sys.argv[1:])
    for resource_dir in sorted(LABELS.keys() | LINKS.keys()):
        strings(platform, destination, resource_dir)
    marks(platform, destination)
