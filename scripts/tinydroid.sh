#!/usr/bin/env bash
# NativeDo UI checks on an x86-64 Amp orb without KVM.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
version=0.11.1
sha=5992849816d796eb83c7177674d06cd50eda7677cad707b0b0c2a509f7609105
base="$HOME/.local/share/nativedo"
runtime="$base/tinydroid-$version"
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
adb=("$sdk/platform-tools/adb" -s emulator-5554)

case ${1:-desktop} in
  setup)
    [[ $(uname -m) == x86_64 ]] || exit 1
    [[ ! -x $runtime/tinydroid ]] || exit 0
    umask 077
    mkdir -p "$base"
    tmp=$(mktemp -d "$base/.download.XXXXXX")
    trap 'rm -rf "$tmp"' EXIT
    curl --compressed -fsSL --max-time 60 -o "$tmp/archive" \
      "https://github.com/zhinea/tinydroid/releases/download/v$version/tinydroid-v$version-linux-x86_64.tar.xz"
    echo "$sha  $tmp/archive" | sha256sum -c -
    tar -xJf "$tmp/archive" -C "$tmp"
    mv -T "$tmp/tinydroid-linux-x86_64" "$runtime"
    exit 0 ;;
  stop) exec amp orb service stop tinydroid ;;
  run|seed-cache|prefetch)
    if [[ $# == 1 ]]; then
      project="$root/apps/android/telegram"
      export CCACHE_DIR="$HOME/.cache/nativedo/ccache-4.14.4/arm64-debug"
      export CCACHE_COMPILERCHECK=content
      launcher="${CCACHE_DIR%/*}/ccache"
      seed="$HOME/.cache/nativedo/gradle-v1"
      export TINYDROID_BUILD_CACHE="$seed/tasks"
      if [[ $1 == prefetch ]]; then
        "$root/scripts/tinydroid-cache.sh" gradle &
        download=$!
        if ! "$root/scripts/tinydroid-cache.sh" restore; then
          echo 'No usable TinyDroid compiler cache; building locally.' >&2
        fi
        if ! wait "$download"; then
          echo 'No usable TinyDroid Gradle cache; resolving locally.' >&2
        fi
        exit 0
      fi
      prefetch=''
      if [[ $1 == seed-cache ]]; then
        "$root/scripts/tinydroid-cache.sh" prepare
      elif ! compgen -G "$project/TMessagesProj/.cxx/Debug/*/arm64-v8a/build.ninja" >/dev/null; then
        # Configure needs the launcher path, not the downloaded entries. Wait
        # for both restores before any compilation can write to their caches.
        "$root/scripts/tinydroid-cache.sh" prepare || echo 'No ccache launcher; compiling locally.' >&2
        "$root/scripts/tinydroid.sh" prefetch &
        prefetch=$!
        trap 'wait "$prefetch" || true' EXIT
      fi
      if [[ -x $launcher ]]; then
        export CMAKE_C_COMPILER_LAUNCHER="$launcher" CMAKE_CXX_COMPILER_LAUNCHER="$launcher"
      fi
      # abiFilter alone still compiles Telegram's native code for all three ABIs.
      gradle=("$project/gradlew" -p "$project" --no-daemon --console=plain
              -PabiFilter=arm64-v8a -Pandroid.injected.build.abi=arm64-v8a)
      jobs=0
      if [[ $1 == seed-cache ]]; then
        gradle+=(--build-cache -I "$root/scripts/tinydroid-cache.gradle")
        gradle+=(--max-workers=2 '-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8')
        jobs=$(nproc)
      elif (( $(awk '/^MemTotal:/ {print $2}' /proc/meminfo) < 6000000 )); then
        # A 4 GB orb gives builds and services 3 GiB together. Gradle's worker
        # limit doesn't reach Ninja, so let the JVM exit before compiling C++.
        if amp orb service list | grep -q '^amp-svc-tinydroid\.service '; then
          amp orb service stop tinydroid
        fi
        gradle+=(--max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1536m -XX:+UseSerialGC -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8')
        jobs=2
      elif [[ -x $launcher ]]; then
        # Use the same compiler fingerprint as the seed on larger orbs too.
        jobs=$(nproc)
      fi
      if (( jobs )); then
        "${gradle[@]}" ':TMessagesProj:configureCMakeDebug[arm64-v8a]'
      fi
      if [[ -n $prefetch ]]; then
        wait "$prefetch" || echo 'Cache prefetch failed; continuing locally.' >&2
        trap - EXIT
      fi
      if (( jobs )); then
        native=("$project"/TMessagesProj/.cxx/Debug/*/arm64-v8a/build.ninja)
        [[ ${#native[@]} == 1 && -f ${native[0]} ]] || { echo 'Expected one ARM64 CMake configuration' >&2; exit 1; }
        # Both launchers use the same immutable NDK binary. Hash it once per
        # Ninja invocation instead of reading 129 MiB for each translation unit.
        clang="$sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
        cmake_files="${native[0]%/*}/CMakeFiles"
        if [[ $clang -ef $clang++ ]] &&
            grep -Fxq "set(CMAKE_C_COMPILER \"$clang\")" "$cmake_files"/*/CMakeCCompiler.cmake &&
            grep -Fxq "set(CMAKE_CXX_COMPILER \"$clang++\")" "$cmake_files"/*/CMakeCXXCompiler.cmake; then
          fingerprint=$(sha256sum "$clang")
          export CCACHE_COMPILERCHECK="string:${fingerprint%% *}"
        fi
        "$sdk/cmake/3.22.1/bin/ninja" -C "${native[0]%/*}" -j "$jobs" tmessages.49 twidget
        export CCACHE_COMPILERCHECK=content
        if [[ $1 == seed-cache ]]; then
          # Warm the compilation and dex graphs without packaging or signing.
          "${gradle[@]}" :nativedo:mergeExtDexDebug :nativedo:mergeLibDexDebug :nativedo:mergeProjectDexDebug \
            :nativedo:mergeDebugJavaResource :nativedo:compressDebugAssets :nativedo:l8DexDesugarLibDebug
          exec "$launcher" --show-stats
        fi
      fi
      if [[ -d $seed/modules-2 && ${TINYDROID_NO_GRADLE_CACHE:-0} != 1 ]]; then
        export GRADLE_RO_DEP_CACHE="$seed"
        gradle+=(--build-cache -I "$root/scripts/tinydroid-cache.gradle")
      fi
      "${gradle[@]}" :nativedo:assembleDebug
      out="$root/apps/android/nativedo/build/outputs/apk/debug"
      apks=("$out"/*-arm64-v8a.apk)
      [[ ${#apks[@]} == 1 && -f ${apks[0]} ]] || { echo "Expected one ARM64 Debug APK under $out; pass its path explicitly" >&2; exit 1; }
      apk=${apks[0]}
    else
      apk=$2
    fi
    pkg=$("$sdk/build-tools/36.0.0/aapt" dump badging "$apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
    case $pkg in
      io.github.baba983.nativedo|io.github.baba983.nativedo.debug) ;;
      *) echo 'Expected a NativeDo APK' >&2; exit 1 ;;
    esac
    unzip -Z1 "$apk" | grep '^lib/arm64-v8a/.*\.so$' >/dev/null || { echo 'Expected ARM64 libraries' >&2; exit 1; } ;;
  start|desktop|screenshot) ;;
  *) echo 'Usage: scripts/tinydroid.sh setup|prefetch|start|run [apk]|screenshot|desktop|stop' >&2; exit 2 ;;
esac

chrome=$(printf '%s\n' "$HOME"/.agent-browser/browsers/chrome-*/chrome | sort -V | tail -1)
[[ -x $chrome ]] || { echo 'Missing Chrome: run agent-browser install' >&2; exit 1; }
"$root/scripts/tinydroid.sh" setup
amp orb service start tinydroid --port 18080 --cwd "$runtime" --command \
  "exec env -i HOME=\"\$HOME\" PATH=/usr/bin:/bin TINYDROID_BROWSER='$chrome' ./tinydroid --serve 18080 --net --adb"
timeout 15 "${adb[@]}" wait-for-device
[[ $("${adb[@]}" shell getprop ro.product.model) == Tinydroid ]] || { echo 'Unexpected ADB device' >&2; exit 1; }

case ${1:-desktop} in
  run)
    "${adb[@]}" install -r "$apk"
    "${adb[@]}" shell am start -n "$pkg/io.github.baba983.nativedo.app.NativeDoActivity" ;;
  screenshot)
    umask 077
    mkdir -p "$root/.amp/in/artifacts"
    image="$root/.amp/in/artifacts/tinydroid-$(date +%s%N).png"
    "${adb[@]}" exec-out screencap -p >"$image"
    identify "$image" ;;
  desktop)
    exec "$chrome" --ozone-platform=wayland --no-first-run --no-default-browser-check \
      --user-data-dir="${XDG_RUNTIME_DIR:?}/tinydroid-chrome" --app=http://localhost:18080/ ;;
esac
