#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL}"
adb="$ANDROID_HOME/platform-tools/adb"
jar="$ANDROID_HOME/platforms/android-35/android.jar"
apk=app/build/outputs/apk/debug/app-debug.apk
tmp=$(mktemp -d)
device="/data/local/tmp/leqi-smoke-${tmp##*/}"
trap 'rm -rf "$tmp"; "$adb" shell rm -rf "$device" >/dev/null' EXIT
mkdir "$tmp/classes"
javac -encoding UTF-8 -cp "$jar:app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes" -d "$tmp/classes" tests/CoreSmoke.java
"$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 28 --lib "$jar" --output "$tmp/check.jar" "$tmp/classes/party/xiaoyu/leqi/"CoreSmoke*.class
unzip -joq "$apk" "lib/arm64-v8a/*.so" -d "$tmp"
"$adb" shell mkdir "$device"
"$adb" push "$apk" "$tmp/check.jar" "$tmp"/*.so "$device/" >/dev/null
"$adb" shell "chmod 444 $device/* && CLASSPATH=$device/check.jar:$device/app-debug.apk app_process -Djava.library.path=$device:/system/lib64 /system/bin party.xiaoyu.leqi.CoreSmoke $device"
