#!/usr/bin/env bash
# Check the signed file, including after a product build has repackaged it.
set -euo pipefail
export LC_ALL=C
trap 'echo "WireGuard APK verification failed at line $LINENO" >&2' ERR
abi=${1:?Expected ABI}
apk=${2:?Signed Live APK}
case "$abi" in
    arm64-v8a) machine=AArch64 ;;
    x86_64) machine='Advanced Micro Devices X86-64' ;;
    *) echo "Unsupported WireGuard ABI: $abi" >&2; exit 2 ;;
esac
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
readelf="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
lib="lib/$abi/libwg.so"
"$tools/apksigner" verify "$apk"
"$tools/zipalign" -c -P 16 4 "$apk"
badging=$("$tools/aapt2" dump badging "$apk")
grep -Fq "package: name='org.jesusos.wgmanager'" <<<"$badging"
grep -Fq "launchable-activity: name='org.jesusos.wgmanager.LiveActivity'" <<<"$badging"
grep -Fxq "native-code: '$abi'" <<<"$badging"
grep -Fxq "minSdkVersion:'33'" <<<"$badging"

# zipalign skips compressed entries. A preinstalled APK has to work without
# an installer extracting libwg.so to a separate native library directory.
[[ $(unzip -Z1 "$apk" | grep '^lib/.' | grep -v '/$') == "$lib" ]]
unzip -lv "$apk" "$lib" | awk '$2 == "Stored" { found++ } END { exit found != 1 }'
elf=$(unzip -p "$apk" "$lib" | "$readelf" -h -l -d --dyn-syms -)
grep -Eq '^  Class: +ELF64$' <<<"$elf"
grep -Eq '^  Type: +DYN ' <<<"$elf"
grep -Eq "^  Machine: +$machine$" <<<"$elf"
grep -Fq 'Library soname: [libwg.so]' <<<"$elf"
awk '
    $1 == "LOAD" { loads++; if ($NF != "0x4000") bad = 1 }
    $2 == "(NEEDED)" && $NF !~ /^\[lib(c|dl|log|m)\.so\]$/ { bad = 1 }
    /TEXTREL/ { bad = 1 }
    END { exit !loads || bad }
' <<<"$elf"
for method in open socket configure stats close; do
    grep -Eq "FUNC +GLOBAL +DEFAULT +[0-9]+ Java_org_jesusos_wgmanager_NativeDevice_$method$" <<<"$elf"
done

manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
grep -Eq ':extractNativeLibs\([^)]+\)=false' <<<"$manifest"
grep -Eq ':testOnly\([^)]+\)=true' <<<"$manifest"
grep -Eq ':allowBackup\([^)]+\)=false' <<<"$manifest"
grep -Fq 'android.net.VpnService' <<<"$manifest"
grep -Fq 'android.permission.BIND_VPN_SERVICE' <<<"$manifest"
[[ $(grep -c 'E: service ' <<<"$manifest") == 1 ]]
grep -Fq 'android.permission.RECEIVE_BOOT_COMPLETED' <<<"$manifest"
[[ $(grep -c 'E: receiver ' <<<"$manifest") == 1 ]]
receiver=$(awk '/E: receiver / { found=1; indent=index($0,"E:"); print; next }
    found && index($0,"E:") == indent { exit }
    found { print }' <<<"$manifest")
grep -Eq ':name\([^)]+\)="\.BootReceiver"' <<<"$receiver"
grep -Eq ':exported\([^)]+\)=false' <<<"$receiver"
[[ $(grep -c 'E: action ' <<<"$receiver") == 1 ]]
grep -Fq '"android.intent.action.BOOT_COMPLETED"' <<<"$receiver"
if grep -Eq 'E: (provider|instrumentation)' <<<"$manifest"; then
    echo "Unexpected component in Live APK" >&2
    exit 1
fi
for action in IMPORT_FILE IMPORT_QR; do
    grep -Fq "org.jesusos.wgmanager.action.$action" <<<"$manifest"
done
grep -Fq 'android.permission.CAMERA' <<<"$manifest"
if grep -Eq 'android.permission.(READ_MEDIA|READ_EXTERNAL|WRITE_EXTERNAL|MANAGE_EXTERNAL)' <<<"$manifest"; then
    echo "Unexpected storage permission in Live APK" >&2
    exit 1
fi
echo "Verified WireGuard $abi APK, JNI exports and 16 KiB alignment"
