"""Configure a clean LineageOS Updater tree for one private JesusOS feed."""
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "platform"))
import trust

UPSTREAM = "https://download.lineageos.org/api/v2/devices/{device}/builds"


def configure(root, config, channel):
    trust.need(channel in ("experimental", "stable"), "unknown release channel")
    host = trust.parse_host(trust.read(config / "host", "host", 1024, private=True))
    trust.need(re.match(r"^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)", host)
               and host.replace(".", "").isdigit(), "expected a private IPv4 address")
    pem = trust.parse_ca(trust.read(config / "ca.pem", "ca.pem", 16384, private=True))
    url = f"https://{host}:8443/{channel}/{{device}}/{{type}}/{{incr}}"
    manifest = root / "AndroidManifest.xml"
    defaults = root.parents[1] / "default-permissions_org.lineageos.updater.xml"
    strings = root / "res/values/strings.xml"
    repository = root / "java/org/lineageos/updater/data/UpdatesRepository.kt"
    cert = root / "res/raw/jesusos_ota.pem"
    xml = root / "res/xml/jesusos_ota.xml"
    # Only Updater trusts this issuer, and only for the exact feed host.
    changes = {}
    for file, old, new in (
        (manifest, 'android:usesCleartextTraffic="false"',
         'android:networkSecurityConfig="@xml/jesusos_ota"\n        android:usesCleartextTraffic="false"'),
        # SDK 37 requires a separate permission to reach LAN addresses on Wi-Fi.
        (manifest, '<uses-permission android:name="android.permission.INTERNET" />',
         '<uses-permission android:name="android.permission.INTERNET" />\n'
         '    <uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />'),
        (defaults, '<permission name="android.permission.POST_NOTIFICATIONS" fixed="false"/>',
         '<permission name="android.permission.POST_NOTIFICATIONS" fixed="false"/>\n'
         '        <permission name="android.permission.ACCESS_LOCAL_NETWORK" fixed="false"/>'),
        (strings, UPSTREAM, url),
        # This feed starts empty. Announce the first release even without a cached update.
        (repository, "if (localUpdates.isNotEmpty() && networkUpdates.any",
         "if (networkUpdates.any"),
    ):
        data = changes.get(file) or file.read_text()
        if data.count(new) == 1 and old not in data.replace(new, ""):
            continue
        trust.need(data.count(old) == 1 and new not in data, "unexpected Updater revision")
        if file == manifest and "networkSecurityConfig" in new:
            trust.need("networkSecurityConfig" not in data, "existing Updater trust policy")
        changes[file] = data.replace(old, new)
    for file, content in (
        (cert, pem),
        (xml, trust.CONFIG.format(host=host, name="jesusos_ota").encode()),
    ):
        if file.exists():
            trust.need(file.read_bytes() == content, "different existing feed configuration")
        else:
            changes[file] = content.decode()
    for file, content in changes.items():
        file.parent.mkdir(exist_ok=True)
        file.write_text(content)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Run from platform root: configure.py PRIVATE_CONFIG experimental|stable")
    try:
        configure(Path("packages/apps/Updater/app/src/main"),
                  trust.private_dir(sys.argv[1], "PRIVATE_CONFIG"), sys.argv[2])
    except trust.Refused as error:
        sys.exit(str(error))
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Invalid or unreadable Updater input ({type(error).__name__})")
