#!/usr/bin/env bash
# Build both samples, or reuse an ARM64 NativeDo fixture from the same Telegram pin.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
project="$root/apps/android/telegram"
out=${1:?Usage: build-pair.sh NEW_APK_DIR [NATIVEDO_FIXTURE_APK]}
mkdir -p "$(dirname "$out")"
mkdir "$out"
gradle=(--no-daemon --max-workers=1 --console=plain --build-cache
        '-Dorg.gradle.jvmargs=-Xmx1856m -XX:+UseSerialGC -XX:NewRatio=8 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8')
if [[ $# == 2 ]]; then
    cp "$2" "$out/nativedo.apk"
else
    native=("$project/gradlew" -p "$project" "${gradle[@]}" -PabiFilter=arm64-v8a
            -Pandroid.injected.build.abi=arm64-v8a -Pnativedo.fakeSite=true)
    # As in tinydroid.sh, don't keep Gradle in memory during the C++ build.
    "${native[@]}" ':TMessagesProj:configureCMakeDebug[arm64-v8a]'
    ninja=("$project"/TMessagesProj/.cxx/Debug/*/arm64-v8a/build.ninja)
    [[ ${#ninja[@]} == 1 && -f ${ninja[0]} ]]
    "${ANDROID_HOME:-$HOME/Android/Sdk}/cmake/3.22.1/bin/ninja" -C "${ninja[0]%/*}" -j2 tmessages.49 twidget
    "${native[@]}" :nativedo:assembleDebug :nativedo:assembleDebugAndroidTest
    cp "$root"/apps/android/nativedo/build/outputs/apk/debug/*-fixture-arm64-v8a.apk "$out/nativedo.apk"
    # Injected ABI builds leave the test APK in intermediates, unlike an ordinary build.
    cp "$root"/apps/android/nativedo/build/intermediates/apk/androidTest/debug/*.apk "$out/tests.apk"
fi

# The merge itself contains NativeDo hooks. Its second parent is the pure upstream squash.
merge=$(PYTHONPATH="$root/scripts" python3 -c 'import telegramlib as t; print(t.subtree_base_commit(t.repo_root()))')
mkdir -p "$root/.amp/in/orb-backup"
ref=$(mktemp -d "$root/.amp/in/orb-backup/reference.XXXXXXXX")
trap 'rm -rf "$ref"' EXIT
git -C "$root" archive "$merge^2" | tar -x -C "$ref"
for module in media jlatexmath; do
    dir=TMessagesProj_Modules/$module
    tar -C "$project/$dir" --exclude=build --exclude=.gradle --exclude=.git --exclude=local.properties -cf - . | tar -C "$ref/$dir" -xf -
done
install -D -m 600 "$here/telegram/FixtureActivity.java" "$ref/TMessagesProj/src/debug/java/offline/FixtureActivity.java"
install -D -m 600 "$here/telegram/AndroidManifest.xml" "$ref/TMessagesProj_App/src/afatDebug/AndroidManifest.xml"
unzip -q "$out/nativedo.apk" lib/arm64-v8a/libtmessages.49.so lib/arm64-v8a/libtwidget.so -d "$ref"
reference=("$ref/gradlew" -p "$ref" "${gradle[@]}" -I "$here/telegram/ref.gradle")
# Drop Kotlin build-logic and dependency dexing state before compiling Telegram's Java sources.
"${reference[@]}" :TMessagesProj_App:mergeExtDexAfatDebug
"${reference[@]}" :TMessagesProj_App:assembleAfatDebug
cp "$ref"/TMessagesProj_App/build/outputs/apk/afat/debug/*.apk "$out/telegram.apk"
