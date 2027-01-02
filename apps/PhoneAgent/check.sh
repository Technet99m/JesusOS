#!/usr/bin/env bash
# Check the product APK and optional emulator test variant. No guest access.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
case ${JESUSOS_ARCH:-x86_64} in
    x86_64)
        abi=x86_64
        machine='Advanced Micro Devices X86-64'
        ;;
    arm64)
        abi=arm64-v8a
        machine=AArch64
        ;;
    *)
        echo 'Expected JESUSOS_ARCH x86_64 or arm64' >&2
        exit 2
        ;;
esac
work=$(mktemp -d "$(dirname "${1:?PhoneAgent.apk required}")/peer-check.XXXXXXXX")
for apk in "$1" "${2:-}"; do
    if [[ -z $apk ]]; then continue; fi
    "$tools/apksigner" verify "$apk"
    manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
    grep -Fq 'org.jesusos.phoneagent' <<<"$manifest"
    grep -Fq 'org.jesusos.phoneagent.tasks' <<<"$manifest"
    grep -Fq 'android.permission.BIND_ACCESSIBILITY_SERVICE' <<<"$manifest"
    grep -Fq 'android.permission.BIND_NOTIFICATION_LISTENER_SERVICE' <<<"$manifest"
    grep -Eq 'android:persistent\(0x[0-9a-f]+\)=true' <<<"$manifest"
    permissions=$("$tools/aapt2" dump permissions "$apk")
    allowed=$(sed "s/.*/uses-permission: name='&'/" "$here/permissions.txt")
    if [[ $permissions != "package: org.jesusos.phoneagent"$'\n'"$allowed" ]]; then
        echo 'Phone Use may request only the access in permissions.txt, in that order' >&2
        exit 1
    fi
    if [[ $apk == "$1" ]]; then
        if ! jar tf "$apk" | grep -Fx "lib/$abi/libjesus_phone_peer.so" >/dev/null; then
            echo "Missing $abi peer library in product" >&2
            exit 1
        fi
        unzip -p "$apk" "lib/$abi/libjesus_phone_peer.so" >"$work/peer.so"
        LC_ALL=C readelf -h "$work/peer.so" | grep -E "^ +Machine: +$machine$" >/dev/null || {
            echo "Phone Use native library does not match $abi" >&2
            exit 1
        }
        "$tools/zipalign" -c -P 16 4 "$apk"
        if grep -Eq 'DecisionProvider|android.permission.DUMP|testOnly' <<<"$manifest"; then
            echo 'Lab bridge found in product' >&2
            exit 1
        fi
    else
        grep -Fq 'DecisionProvider' <<<"$manifest"
        grep -Fq 'android.permission.DUMP' <<<"$manifest"
        grep -Fq 'testOnly' <<<"$manifest"
    fi
done
jdk=${JAVA_HOME:-$(dirname "$(dirname "$(realpath "$(command -v javac)")")")}
cc -Wall -Wextra -Werror -I"$jdk/include" -I"$jdk/include/linux" \
    "$here/tests/peer_test.c" -o "$work/peer-test"
"$work/peer-test"
javac --release 11 -Xlint:all -Werror -d "$work" \
    "$here/src/org/jesusos/phoneagent/TaskLog.java" "$here/tests/TaskLogTest.java"
java -cp "$work" org.jesusos.phoneagent.TaskLogTest
src="$here/src/org/jesusos/phoneagent"
javac --release 11 -Xlint:all -Werror -d "$work" "$src/DevelopmentBuild.java" "$here/tests/DevelopmentBuildTest.java"
java -cp "$work" org.jesusos.phoneagent.DevelopmentBuildTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/Fields.java" "$src/DraftEdit.java" "$src/DraftSources.java" \
    "$here/tests/DraftSourcesTest.java" "$here/tests/DraftEditTest.java"
java -cp "$work" org.jesusos.phoneagent.DraftSourcesTest
java -cp "$work" org.jesusos.phoneagent.DraftEditTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/ProgressGuard.java" "$here/tests/ProgressGuardTest.java"
java -cp "$work" org.jesusos.phoneagent.ProgressGuardTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/TaskText.java" "$here/tests/TaskTextTest.java"
java -cp "$work" org.jesusos.phoneagent.TaskTextTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/Fields.java" "$here/tests/InputTest.java"
java -cp "$work" org.jesusos.phoneagent.InputTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/GestureFrame.java" "$here/tests/GestureFrameTest.java"
java -cp "$work" org.jesusos.phoneagent.GestureFrameTest
javac --release 11 -Xlint:all -Werror -d "$work" "$src/AppTasks.java" "$here/tests/AppTasksTest.java"
java -cp "$work" org.jesusos.phoneagent.AppTasksTest
mkdir "$work/settings"
mapfile -d '' settings < <(find "$here/tests/settings" -name '*.java' -print0)
javac --release 11 -Xlint:all -Werror -d "$work/settings" "${settings[@]}" "$src/SettingsScope.java"
java -cp "$work/settings" org.jesusos.phoneagent.SettingsScopeTest
mkdir "$work/mobile"
mapfile -d '' mobile < <(find "$here/tests/mobile" -name '*.java' -print0)
javac --release 11 -Xlint:all -Werror -d "$work/mobile" "${mobile[@]}" "$src/MobileChat.java"
java -cp "$work/mobile" org.jesusos.phoneagent.MobileChatTest
mkdir "$work/card"
mapfile -d '' card < <(find "$here/tests/card" -name '*.java' -print0)
javac --release 11 -Xlint:all -Werror -d "$work/card" "${card[@]}" "$src"/{QuickChatCard,ChatHold}.java
java -cp "$work/card" org.jesusos.phoneagent.QuickChatCardTest
if [[ -n ${ANDROID_ALL_JAR:-} ]]; then
    mkdir "$work/spans"
    mapfile -d '' spans < <(find "$here/tests/spans" -name '*.java' -print0)
    javac --release 11 -Xlint:all,-classfile -Werror -cp "$ANDROID_ALL_JAR" -d "$work/spans" \
        "$src/DraftFormatting.java" "${spans[@]}"
    java -cp "$work/spans:$ANDROID_ALL_JAR" org.jesusos.phoneagent.DraftFormattingTest
fi
if [[ -n ${ANDROID_JSON_JAR:-} ]]; then
    javac --release 11 -Xlint:all -Werror -cp "$work:$ANDROID_JSON_JAR" -d "$work" \
        "$src/GeneralTask.java" "$here/tests/GeneralTaskTest.java"
    java -cp "$work:$ANDROID_JSON_JAR" org.jesusos.phoneagent.GeneralTaskTest
    javac --release 11 -Xlint:all -Werror -cp "$work:$ANDROID_JSON_JAR" -d "$work" \
        "$src"/{AskFirst,Permit,Surroundings,ScreenText,Fields}.java "$here/tests/AskFirstTest.java"
    java -cp "$work:$ANDROID_JSON_JAR" org.jesusos.phoneagent.AskFirstTest
    mkdir "$work/asks"
    mapfile -d '' asks < <(find "$here/tests/asks" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/asks" \
        "${asks[@]}" "$src"/{Asks,AskFirst,Fields}.java
    java -cp "$work/asks:$ANDROID_JSON_JAR" org.jesusos.phoneagent.AsksTest
    mkdir "$work/actions"
    mapfile -d '' actions < <(find "$here/tests/actions" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/actions" "${actions[@]}" \
        "$src"/{ActionBroker,ActionPolicy,AskFirst,Consent,DeviceAction,OpenConsent,Plan,Refusal,Upload}.java
    java -cp "$work/actions:$ANDROID_JSON_JAR" org.jesusos.phoneagent.ActionBrokerTest
    mkdir "$work/endpoint"
    mapfile -d '' endpoint < <(find "$here/tests/endpoint" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/endpoint" \
        "${endpoint[@]}" "$src/GuestEndpoint.java" "$src/JsonLine.java" "$src/Decisions.java"
    java -cp "$work/endpoint:$ANDROID_JSON_JAR" org.jesusos.phoneagent.GuestEndpointTest
    mkdir "$work/system"
    mapfile -d '' system < <(find "$here/tests/system" "$here/tests/device" "$here/tests/endpoint/android/net" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/system" "${system[@]}" \
        "$src"/{SystemEndpoint,SystemControls,StoredSetting,Brightness,AdaptiveBrightness,ScreenTimeout}.java \
        "$src"/{AutoRotate,ScreenRotation,Volume,RingerMode,Radio,Wifi,Bluetooth,Battery,JsonLine}.java
    java -cp "$work/system:$ANDROID_JSON_JAR" org.jesusos.phoneagent.SystemEndpointTest
    mkdir "$work/packages"
    mapfile -d '' packages < <(find "$here/tests/packages" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/packages" "${packages[@]}" \
        "$src"/{ActionBroker,ActionPolicy,AskFirst,Consent,DeviceAction,Fields,Plan,Refusal,Upload}.java \
        "$src"/{ApkStage,AppFacts,ForegroundStart,PackageActions,PackageOperations,PackageResult}.java
    java -cp "$work/packages:$ANDROID_JSON_JAR" org.jesusos.phoneagent.PackageActionsTest
    mkdir "$work/notifications"
    mapfile -d '' notifications < <(find "$here/tests/notifications" -name '*.java' -print0)
    javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JSON_JAR" -d "$work/notifications" \
        "${notifications[@]}" "$src/AppExclusions.java" "$src"/Notification{Access,Actions,Note,Reader,Store}.java \
        "$src"/{ActionBroker,ActionPolicy,AskFirst,Consent,DeviceAction,Fields,Plan,Refusal,Upload}.java
    java -cp "$work/notifications:$ANDROID_JSON_JAR" org.jesusos.phoneagent.NotificationsTest
fi
echo 'Phone Use package and socket checks passed'
