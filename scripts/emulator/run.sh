#!/usr/bin/env bash
# Boots an emulator, runs one command against it and says how the emulator ended.
#
#     run.sh OUTPUT_DIR COMMAND...
#
# The image is AOSP without Google's services: Android kills an app that uses a provider of theirs
# whenever that process restarts, which looks like a crash of ours.
set -uo pipefail

output=$1
shift
image="system-images;android-34;default;x86_64"
sdk=$ANDROID_HOME
tools=$sdk/cmdline-tools/latest/bin
export ANDROID_AVD_HOME=$HOME/.android/avd
export ANDROID_SERIAL=emulator-5554
export PATH=$sdk/platform-tools:$PATH
mkdir -p "$output" "$ANDROID_AVD_HOME"

(yes || true) | "$tools/sdkmanager" --licenses > /dev/null
"$tools/sdkmanager" --install emulator platform-tools "$image" > /dev/null || exit 3
echo no | "$tools/avdmanager" create avd --force -n flow --package "$image" --device pixel_6 > /dev/null || exit 3
printf 'hw.cpu.ncore=4\nhw.ramSize=4096M\n' >> "$ANDROID_AVD_HOME/flow.avd/config.ini"

# Lavapipe, because the emulator itself crashes now and then on its default renderer, SwiftShader.
"$sdk/emulator/emulator" -port 5554 -avd flow -no-window -gpu lavapipe -no-snapshot -noaudio \
    -no-boot-anim -camera-back none -no-metrics > "$output/emulator.txt" 2>&1 &
emulator=$!

booted=
for _ in $(seq 150); do
    kill -0 $emulator 2> /dev/null || break
    if [ "$(timeout 10 adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; then
        booted=yes
        break
    fi
    sleep 2
done

code=3
if [ -n "$booted" ]; then
    # Shared storage and the system's own start-up work come after that property.
    timeout 120 adb shell am wait-for-broadcast-idle > /dev/null || true
    for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
        timeout 20 adb shell settings put global $scale 0
    done
    "$@"
    code=$?
fi
# A crashing emulator is gone for adb at once, but its process lives until its core is written.
[ $code -ne 2 ] || timeout 60 tail --pid=$emulator -f /dev/null

if kill -0 $emulator 2> /dev/null; then
    echo "EMULATOR: still running"
    timeout 20 adb emu kill > /dev/null
    timeout 30 tail --pid=$emulator -f /dev/null || kill -9 $emulator
else
    wait $emulator
    echo "EMULATOR: ended by itself, status $?"
    tail -40 "$output/emulator.txt"
fi
[ -n "$booted" ] || echo "EMULATOR: never finished booting"
exit $code
