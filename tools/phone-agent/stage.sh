#!/usr/bin/env bash
# Only run inside a fresh, private staging tree, after staging the runtime policy.
set -euo pipefail
umask 077
stage=$(realpath -e -- "${1:?fresh staging tree required}")
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../.." && pwd -P)
src=$root/apps/PhoneAgent
[[ $(realpath -e "$src") == "$src" && ! -L $here/jesus_phone.te ]]
policy=$stage/runtime-policy
[[ ! -L $policy && -d $policy ]]
for path in "$stage/product.mk" "$policy"/{seapp_contexts,mac_permissions.xml,jesus_runtime.te}; do
  [[ -f $path && ! -L $path && $(stat -c %h "$path") == 1 ]]
done
[[ ! -e $policy/jesus_phone.te && ! -L $policy/jesus_phone.te ]]
module=$stage/JesusPhoneAgent
mkdir "$module"
(
  cd "$src"
  [[ ! -L src && ! -L res && ! -L native ]]
  {
    printf '%s\0' Android.bp AndroidManifest.xml native/peer.c
    find src res -mindepth 1 ! -type d -print0
  } | while IFS= read -r -d '' path; do
    [[ $path =~ ^(Android\.bp|AndroidManifest\.xml|native/peer\.c|src/[A-Za-z0-9_/-]+\.java|res/[A-Za-z0-9_/-]+\.xml)$ ]]
    [[ -f $path && ! -L $path && $(stat -c %h "$path") == 1 ]]
    mkdir -p -- "$(dirname "$module/$path")"
    install -m600 -- "$path" "$module/$path"
  done
)
[[ -f $module/src/org/jesusos/phoneagent/AgentService.java ]]
install -m600 "$here/jesus_phone.te" "$policy/jesus_phone.te"
python3 -IB - "$policy/mac_permissions.xml" <<'PY'
from pathlib import Path
from xml.etree import ElementTree as XML
import sys

file = Path(sys.argv[1])
tree = XML.parse(file)
signer, = tree.findall('./signer[@signature="@JESUS_CLIENT"]')
name = "org.jesusos.phoneagent"
if tree.find(f'.//package[@name="{name}"]') is not None:
    sys.exit("Duplicate Phone Use package")
package = XML.SubElement(signer, "package", name=name)
XML.SubElement(package, "seinfo", value="jesus_phone")
tree.write(file, encoding="utf-8", xml_declaration=True)
PY
cat >>"$policy/seapp_contexts" <<'POLICY'

user=_app isPrivApp=false seinfo=jesus_phone name=org.jesusos.phoneagent domain=jesus_phone type=app_data_file levelFrom=all
POLICY
cat >>"$stage/product.mk" <<'MAKE'

ifeq ($(TARGET_PRODUCT)-$(TARGET_BUILD_VARIANT),lineage_sdk_phone_x86_64-userdebug)
PRODUCT_PACKAGES += JesusPhoneAgent
endif
MAKE
