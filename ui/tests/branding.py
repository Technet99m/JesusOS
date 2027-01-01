# SPDX-FileCopyrightText: The JesusOS Project
# SPDX-License-Identifier: Apache-2.0
"""Audit effective strings in the isolated platform fixture, including every locale."""

import json
import re
import struct
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

platform = Path(sys.argv[1])
overlay = platform / "vendor/jesus/branding"
old = re.compile(r"lineage|lienage|لاینیج|لینیِج|লিনি[য়য]়?েজ", re.IGNORECASE)
protected = {
    "config_externalSystemServer",
    "wizard_script_uri",
    "wizard_script_user_uri",
    "lineage_wizard_script_uri",
    "lineage_wizard_script_user_uri",
    "lineage_wizard_script_managed_profile_uri",
    "services_privacy_policy_uri",
    "services_pp_explanation",
    "services_metrics_label",
    "anonymous_statistics_warning",
    "anonymous_statistics_summary",
    "trust_title",
    "stats_lineage_url",
    "updater_server_url",
    "download_path",
}


def values(file):
    return {s.attrib["name"]: "".join(s.itertext()) for s in ET.parse(file).findall("string")}


count = 0
for module, key in {
    "lineage-sdk/lineage/res/res": "lineage_version",
    "lineage-sdk/packages/LineageSettingsProvider/res": "app_name",
    "packages/apps/LineageParts/res": "lineageparts_title",
    "packages/apps/SetupWizard/app/src/main/res": "os_name",
    "packages/apps/Updater/app/src/main/res": "brand_name",
    "packages/apps/Dialer/java/com/android/dialer/helplines/res": None,
}.items():
    source = platform / module
    assert (overlay / module).is_dir(), module
    if key:
        assert "JesusOS" in values(source / "values/strings.xml")[key], module
    for file in source.glob("values*/*.xml"):
        if file.name not in ("strings.xml", "config.xml"):
            continue
        original = values(file)
        target = overlay / file.relative_to(platform)
        changes = values(target) if target.exists() else {}
        assert changes.keys() <= original.keys() and not protected.intersection(changes), file
        for key, text in original.items():
            if key in ("services_pp_explanation", "services_metrics_label"):
                assert "<xliff:" not in text, (file, key)
            if key in protected or not old.search(text):
                continue
            new = changes[key]
            assert "JesusOS" in new and not old.search(new), (file, key, new)
            if not key.endswith("_url"):
                assert re.findall(r"%[\d$]*s", new) == re.findall(r"%[\d$]*s", text), (file, key)
            count += 1
print(f"Verified {count} localized string replacements")

welcome = overlay / "packages/apps/SetupWizard/app/src/main/res/raw/lottie_welcome.json"
animation = json.loads(welcome.read_text())
assert animation["nm"] == "JesusOS"
assert len([s for s in animation["layers"][0]["shapes"] if s["ty"] == "rc"]) == 36
# The home widget owns the cross. Its viewport can change independently of the overlays.
android = "{http://schemas.android.com/apk/res/android}"
logo = Path(__file__).parents[1] / "vendor/fetch/res/drawable/logo.xml"
source = ET.parse(logo).getroot()
marks = list(overlay.rglob("drawable*/*.xml"))
assert len(marks) == 7
for file in marks:
    vector = ET.parse(file).getroot()
    group = vector.find("group")
    assert group is not None
    for dimension, axis in [("viewportWidth", "X"), ("viewportHeight", "Y")]:
        span = float(source.get(android + dimension)) * float(group.get(android + "scale" + axis))
        inset = float(group.get(android + "translate" + axis))
        assert inset >= 0 and abs(span + 2 * inset - float(vector.get(android + dimension))) < 0.001

for dpi, width in zip(("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"), (256, 384, 512, 768, 1024)):
    for image in ("logo_image", "logo_image_switch", "fastbootd"):
        png = platform / f"bootable/recovery/res-{dpi}/images/{image}.png"
        assert struct.unpack(">IIBB", png.read_bytes()[16:26]) == (width, width * 5 // 8, 8, 2)
