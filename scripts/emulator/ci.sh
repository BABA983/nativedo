#!/usr/bin/env bash
# GitHub's disposable x86_64 AVD. Orbs use run-pair.sh --suite instead.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && -c /dev/kvm ]] || exit 1
./apps/android/telegram/gradlew -p apps/android/telegram --no-daemon --max-workers=2 \
    -PabiFilter=x86_64 -Pandroid.injected.build.abi=x86_64 -Pnativedo.fakeSite=true \
    :nativedo:assembleDebug :nativedo:assembleDebugAndroidTest
sudo chown -R "$USER" "$ANDROID_HOME"
sudo chown "$USER" /dev/kvm
scripts/emulator/run.sh out bash -euo pipefail -c '
    dir=apps/android/nativedo/build
    # Profile transitions must have intermediate frames for the cancellation check.
    adb shell settings put global animator_duration_scale 1
    adb shell wm size 720x1280
    adb shell wm density 320
    adb install -t "$dir"/outputs/apk/debug/*-fixture-x86_64.apk
    adb install -t "$dir"/intermediates/apk/androidTest/debug/*.apk
    python3 scripts/emulator/instrument.py
    adb shell pm clear io.github.baba983.nativedo.fixture | grep -q Success
    adb shell pm grant io.github.baba983.nativedo.fixture android.permission.POST_NOTIFICATIONS
    python3 scripts/emulator/main_tabs.py out/tabs
'
