#!/usr/bin/env bash
# run-pair.sh APK_DIR NEW_OUTPUT_DIR [--suite | SCENARIO.py]
# Each scenario receives telegram, nativedo, then compare, with the same output root.
# --suite also runs NativeDo's cold/warm journeys on the disposable fixture only.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd)
apks=${1:?Expected directory with telegram.apk and nativedo.apk}
out=${2:?Expected a fresh output directory}
scenario=${3:-$here/message_actions.py}
if [[ $scenario == --suite ]]; then scenario=$here/message_actions.py; fi
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
export PATH="$sdk/platform-tools:$PATH" ANDROID_SERIAL=127.0.0.1:15555
unset NATIVEDO_LEGACY_CONTROL
runtime="$HOME/.local/share/nativedo/tinydroid-0.11.1"
chrome=$(printf '%s\n' "$HOME"/.agent-browser/browsers/chrome-*/chrome | sort -V | tail -1)
[[ -x $chrome ]] || { echo 'Install Chrome with agent-browser install' >&2; exit 1; }
"$here/../tinydroid.sh" setup
exec 9<"$runtime/tinydroid"
flock -n 9 || { echo 'Another pair is running' >&2; exit 1; }
devices=$(adb devices | tail -n +2)
if [[ -n $devices ]] || grep -q '/tinydroid$' < <(readlink /proc/[0-9]*/exe); then
    echo 'Stop other TinyDroid instances and disconnect existing devices first' >&2
    exit 1
fi
mkdir -p "$(dirname "$out")" "$here/../../.amp/in/orb-backup"
mkdir "$out"
sha256sum "$apks"/{telegram,nativedo}.apk > "$out/apks.sha256"
if [[ ${3:-} == --suite ]]; then
    sha256sum "$apks/tests.apk" >> "$out/apks.sha256"
fi
for side in telegram nativedo; do
    apk="$apks/$side.apk"
    info=$("$sdk/build-tools/36.0.0/aapt" dump badging "$apk")
    pkg=io.github.baba983.nativedo.fixture
    env_args=(TINYDROID_BROWSER="$chrome")
    options=(--net)
    if [[ $side == telegram ]]; then
        pkg=org.telegram.messenger.beta
        env_args=()
        options=()
        [[ $info != *android.permission.INTERNET* ]] || { echo 'Telegram must be offline' >&2; exit 1; }
    fi
    [[ $info == "package: name='$pkg' "* && $info == *"native-code: 'arm64-v8a'"* && $info == *application-debuggable* ]] || {
        echo "Expected an ARM64 debug fixture: $pkg" >&2; exit 1;
    }
    data=$(mktemp -d "$here/../../.amp/in/orb-backup/pair.XXXXXXXX")
    service="pair-$side-$$"
    cleanup() {
        adb disconnect "$ANDROID_SERIAL" >/dev/null 2>&1 || true
        amp orb service stop "$service" || true
        for _ in {1..50}; do
            if ! grep -q '/tinydroid$' < <(readlink /proc/[0-9]*/exe); then
                rm -rf "$data"
                return
            fi
            sleep 0.2
        done
        echo "TinyDroid still running; check $service before continuing" >&2
        return 1
    }
    mkdir -p "$data/data/app" "$data/storage/emulated/0"
    cp "$apk" "$data/data/app/$pkg.apk"
    if [[ $side == nativedo && ${3:-} == --suite ]]; then
        cp "$apks/tests.apk" "$data/data/app/$pkg.test.apk"
    fi
    echo "${data##*/}" > "$data/storage/emulated/0/pair-id"
    printf -v command '%q ' env -i HOME="$data" PATH=/usr/bin:/bin "${env_args[@]}" \
        ./tinydroid --adb 15555 --locale zh-CN --size 720x1280 --dpi 320 --data "$data" "${options[@]}"
    trap cleanup EXIT
    amp orb service start "$service" --cwd "$runtime" --command "exec $command --serve \$PORT"
    for _ in {1..30}; do
        if adb connect "$ANDROID_SERIAL" 2>/dev/null | grep -q 'connected to '; then break; fi
        sleep 0.5
    done
    [[ $(adb shell getprop ro.product.model) == Tinydroid && $(adb shell cat /sdcard/pair-id) == "${data##*/}" ]] || {
        echo 'Could not confirm isolated TinyDroid storage' >&2; exit 1;
    }
    # ADB accepts commands before TinyDroid finishes scanning data/app.
    deadline=$((SECONDS + 20))
    until [[ $(adb shell pm path "$pkg") == "package:/data/app/$pkg.apk" ]]; do
        (( SECONDS < deadline )) || { echo "TinyDroid did not register $pkg" >&2; exit 1; }
        sleep 0.25
    done
    if [[ $side == telegram ]]; then
        adb shell am start -W -n "$pkg/offline.FixtureActivity"
    fi
    python3 "$scenario" "$side" "$out"
    if [[ $side == nativedo ]]; then
        python3 "$here/telegram_probe.py" check
        if [[ ${3:-} == --suite ]]; then
            for flow in instrument main_tabs topic_reader emoji-recovery selected-body \
                        discovery inbox reading composing media post_actions shell_identity; do
                [[ $(adb shell cat /sdcard/pair-id) == "${data##*/}" ]] || exit 1
                adb shell pm clear io.github.baba983.nativedo.fixture | grep -q Success
                case $flow in
                    instrument) python3 "$here/instrument.py" ;;
                    emoji-recovery|selected-body) python3 "$here/topic_reader.py" "$out/$flow" "--$flow" ;;
                    *) python3 "$here/$flow.py" "$out/$flow" ;;
                esac
            done
        fi
    fi
    for shot in "$out/$side"/*.png; do
        if [[ -f $shot ]]; then identify "$shot" >/dev/null; fi
    done
    trap - EXIT
    cleanup
done
python3 "$scenario" compare "$out"
