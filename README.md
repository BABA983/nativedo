# NativeDo

NativeDo is an unofficial Android app for [LINUX DO](https://linux.do/). Read a
forum topic like a chat, swipe a post to reply, or open a long write-up in the
reader and pick up where you left off.

**[Download the latest APK](https://github.com/BABA983/nativedo/releases/latest)** ·
[Privacy](PRIVACY.md) · [Report an issue](https://github.com/BABA983/nativedo/issues) ·
[Contribute](CONTRIBUTING.md)

On most Android phones, choose the `arm64-v8a.apk` file under **Assets**. If
you're unsure which version fits your device, choose `universal.apk`.

## What it feels like

NativeDo uses Telegram's Android interface for gestures, menus and animations.
Your account, posts and messages stay on LINUX DO. You don't need a Telegram
account.

- **Preview a topic.** Press and hold its avatar to peek at the conversation
  without marking it as read.
- **Look through photos.** Swipe between images from different posts in the
  same topic. Open the drawing tools to mark up a photo for your reply.
- **Write a longer reply.** Expand the composer into a full-screen editor, then
  swipe back to the conversation with your edits intact.
- **Take a conversation private.** Message a post's author with a quote from
  the post. You can check the original or remove the quote before sending.

These examples describe the current `main` branch. The
[release notes](https://github.com/BABA983/nativedo/releases) cover what's in
each published APK.

## Credits

Thank you to the [LINUX DO community](https://linux.do/) for the discussions
that give us a reason to build NativeDo, and to the projects we learned from:

- [Telegram for Android](https://github.com/DrKLO/Telegram) provides the native UI components, gestures and animations.
- [Discourse](https://github.com/discourse/discourse) powers the forum and the APIs NativeDo uses.
- [FluxDO](https://github.com/Lingyan000/fluxdo) informed how NativeDo uses DNS over HTTPS (DoH) with Encrypted Client Hello (ECH).
- [CFluxDo](https://github.com/1molchuan/CFluxDo) inspired NativeDo's approach to testing and selecting Cloudflare edge nodes on the device.

## For developers

See the [code layout](docs/code-layout.md), [Discourse endpoints](contracts/discourse/endpoints.md)
and [contributor guide](CONTRIBUTING.md). Android is the active target; `apps/ios` is a scaffold.

<details>
<summary>Build, sign, test and release NativeDo</summary>

## Layout

- `apps/android/nativedo` — **active app**, our product code.
- `apps/android/telegram` — full upstream Telegram subtree, the Gradle root, and narrow host hooks.
- `contracts/discourse` — the Discourse endpoint contract.
- `fixtures/discourse` — sample wire payloads used by tests.

The legacy `:app` / standalone `TMessagesProj` build was archived at tag
`legacy-partial-mirror` and removed; `apps/android/telegram` is the only Android
build. See [code layout](docs/code-layout.md).

## Setup and run

Use JDK 17, Android SDK platform/build-tools 36, NDK `27.2.12479018` for the app,
NDK `28.2.13676358` for the bundled media3 build, and CMake `3.22.1`. Set
`ANDROID_HOME` or the SDK path in
`apps/android/telegram/local.properties`. Orb setup and CI install this toolchain.

```sh
# Materialize native dependency trees at the subtree's pinned gitlinks.
./scripts/telegram-deps.sh

# Build the debug APKs: arm64-v8a, armeabi-v7a, x86_64 and universal.
./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:assembleDebug --quiet

# Or a single ABI (comma-separated list works too); skips the universal APK.
./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:assembleDebug -PabiFilter=arm64-v8a --quiet
```

APKs land in `apps/android/nativedo/build/outputs/apk/debug/`:
`nativedo-0.1.0-debug-arm64-v8a.apk`, `...-armeabi-v7a.apk`,
`...-x86_64.apk` and `...-universal.apk`. `-PabiFilter=<abi>[,<abi>…]` narrows
the splits to those ABIs and skips the universal APK; plain builds are unchanged.

Alternatively open `apps/android/telegram` in Android Studio and run `nativedo` (`debug`).
No separate Telegram clone or copied prebuilt `.so` is needed for this build.
The subtree import is the pin; dependency and hook tools resolve it from Git history.
CI builds the release APKs on manual runs (`workflow_dispatch`).
Each APK is uploaded as its own unzipped artifact named after the file, so the
download is the `.apk` itself.

There are two variants and no product flavors:

| Variant | Package | Label | What it is |
| :-- | :-- | :-- | :-- |
| `release` | `io.github.baba983.nativedo` | NativeDo | The app users install: no dev tools, not `debuggable` |
| `debug` | `io.github.baba983.nativedo.debug` | NativeDo Dev | The developer build: `src/debug`'s developer menu, glass probe, debug Telegram library |

The `.debug` package installs next to a signed-in release app instead of replacing it, with
its own login, drafts and storage; signing in to the debug app is a separate login.

```sh
./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:assembleRelease --quiet
```

APK names are `nativedo-<versionName>-<abi>.apk`, with `universal` for the
combined package: `nativedo-0.1.0-debug-arm64-v8a.apk`, `nativedo-0.1.0-universal.apk`.

`versionName` is SemVer: the version being published, else the newest `v*` tag (`0.1.0` before
the first release); debug adds `-debug`. A release build's `versionCode` is
the number of first-parent commits on `HEAD`, so a later build always installs as an upgrade; a
release build from a shallow clone stops rather than count too few. The debug build keeps
`versionCode` `1` so hand-installed debug APKs replace each other in either direction. Neither name
carries the commit: the settings screen's footer shows it (`BuildConfig.GIT_COMMIT`).

Published release APKs are signed with a separate release key that only CI holds, as the
repository secrets `NATIVEDO_RELEASE_KEYSTORE_B64`, `NATIVEDO_RELEASE_KEYSTORE_PASSWORD`,
`NATIVEDO_RELEASE_KEY_ALIAS` and `NATIVEDO_RELEASE_KEY_PASSWORD`; the APK job stops without
them. Losing that key means no published install can ever be updated, so keep an offline backup.
A local release build without it uses the shared developer key below, which installs for testing
but cannot update a published install.

The debug build, and a local release build, sign with the shared key when one is configured, which is what lets an
APK from any builder replace the same package in place instead of failing with
`INSTALL_FAILED_UPDATE_INCOMPATIBLE` (-7). The key is never committed. The one key every
builder uses is `~/.nativedo/nativedo-signing.jks` (`CN=Android Debug`, SHA-256
`55:73:6E:EC:…:B3:8E:87`, valid to 2055): the Mac's original debug key, copied out of
`~/.android` so clearing that directory cannot change the app's identity. Keep a backup of
it; losing it means every install has to be removed before the next one lands.

Each builder points at its own copy:

- **Mac or another PC** — copy the `.jks`, then write
  `apps/android/nativedo/keystore.properties` (gitignored):

  ```properties
  storeFile=/path/to/nativedo-signing.jks   # absolute, or relative to apps/android/nativedo
  storePassword=...
  keyAlias=...
  keyPassword=...                            # optional; defaults to storePassword
  ```

  The same four values work as `NATIVEDO_KEYSTORE_FILE`, `NATIVEDO_KEYSTORE_PASSWORD`,
  `NATIVEDO_KEY_ALIAS` and `NATIVEDO_KEY_PASSWORD`.
- **Orb** — add the key to the Amp project's secrets as `NATIVEDO_KEYSTORE_B64`
  (`base64 < nativedo-signing.jks | tr -d '\n'`) plus the three password/alias values;
  `.agents/resume` materializes them into the key path and `keystore.properties` on every wake.
- **CI** — the same four names as repository secrets; the workflow materializes them the same way.

A build without this configuration falls back to that machine's Gradle debug key and says so at
error level, because `--quiet` would otherwise hide it. `:nativedo:signingReport` shows which one
a build used: `Config: shared` is the shared key, `Config: debug` is the per-machine fallback.
A release build has no fallback: without the shared key its APKs are unsigned.

Orb setup sizes Gradle for the machine. The 4 GB and 8 GB orbs keep one worker
and a 1536 MiB or 2 GiB heap respectively. A 16 GB orb gets two workers and a
4 GiB heap; 32 GB and 44 GB orbs get four workers and a 6 GiB heap. These are
Gradle limits, not caps on Ninja or total memory.

For example, a local 16 GB machine can use `~/.gradle/gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8
org.gradle.workers.max=2
org.gradle.parallel=false
kotlin.compiler.execution.strategy=in-process
```

## Preview NativeDo in an Amp orb

On x86-64 orbs, setup caches a checksum-pinned [TinyDroid](https://github.com/zhinea/tinydroid)
release. The first use retries a failed download. No app runs during setup or resume.

```sh
scripts/tinydroid.sh run                 # Build, install and launch ARM64 Debug
scripts/tinydroid.sh run path/to.apk     # Or use an existing NativeDo ARM64 or universal APK
scripts/tinydroid.sh screenshot          # Save the current frame under .amp/in/artifacts/
scripts/tinydroid.sh stop                # Stop the service without uninstalling the app
```

On orbs below 6 GiB, `run` without an APK stops TinyDroid before building. On first use,
Gradle configures CMake and exits. Subsequent runs start with the existing Ninja graph.
Ninja builds the two ARM64 targets with at most two jobs outside the Gradle JVM. Gradle
still checks the native configuration and builds the APK before the script restarts TinyDroid.
The first build can take tens of minutes. Keep the `.cxx` directory
for incremental builds. This path applies only to the ARM64 Debug preview, not release builds
or the full test suite.

To refresh shared caches, run [TinyDroid ARM64 Debug cache](.github/workflows/tinydroid-cache.yml)
manually on `main` after a Telegram, dependency or toolchain update. A clean runner publishes
ccache entries, Gradle task outputs and dependency files for 30 days. It stops before APK
packaging and signing. Never upload a developer's Gradle home or project build directories.

Orb setup leaves plugin resolution to the first Gradle command, which can take longer on a
fresh orb. GitHub authentication is available only after setup. `scripts/tinydroid.sh run` downloads both caches
in parallel before the first ARM64 CMake configuration so Gradle can reuse plugin build outputs.
Each download uses `gh` and the latest successful manual `main` workflow in `BABA983/nativedo`.
It checks GitHub's SHA-256 before installing selected entries atomically. Missing, expired or
invalid downloads fall back to local work independently. Existing Ninja builds keep their objects.

Gradle reads dependencies from a read-only cache and checks task inputs on every run. A new
commit changes `BuildConfig`, so even a documentation commit can trigger app recompilation.
Only TinyDroid Debug opts into these caches. To diagnose a suspect Gradle seed, run
`TINYDROID_NO_GRADLE_CACHE=1 scripts/tinydroid.sh run` (local incremental outputs still apply).
To replace a seed, move `~/.cache/nativedo/gradle-v1` aside with Gradle stopped and run
`scripts/tinydroid.sh prefetch`. Linking, packaging and signing stay local.

`scripts/tinydroid.sh start` starts only the runtime. To interact with it, launch
`scripts/tinydroid.sh` without arguments from Amp Desktop. The service enables app networking
and uses the orb's Chrome for WebView. Keep the screen and ADB local to the orb. For Debug,
use `adb -s emulator-5554 shell input ...` after launch. Wait for the intended screen before
capturing it. TinyDroid stores app data locally under `~/.local/share/nativedo/`; no login
is imported into new orbs. Report compatibility-layer checks separately from host tests and
real-device results.

## Releases

There is one channel: GitHub releases. To publish `main`, run the `ci` workflow on `main` from
the Actions tab (or `gh workflow run ci.yml --ref main -f release_version=0.1.1`) with an unused
SemVer version. The run tags `v<version>`, builds the release APKs and publishes them as the latest
release together with `SHA256SUMS` and `update.json`, the file the app's update check reads. A run
without a version builds and uploads the APKs as artifacts only.

The release notes show on the release page and in the app's update dialog. Pass `release_notes`
to write them yourself; left empty, GitHub lists the PRs merged since the previous `v*` release,
grouped by label as [`.github/release.yml`](.github/release.yml) sets out (`enhancement`, `bug`,
`accessibility`; `documentation` PRs are left out). Label PRs before merging.

The newest release is always at
https://github.com/BABA983/nativedo/releases/latest.

## Checks

Run Gradle commands sequentially. Plain JUnit checks business rules on the host. The Android
test APK targets only the isolated `.fixture` build (`-Pnativedo.fakeSite=true`). The TinyDroid
suite runs it and drives the app against a local site. Only the shared message actions are
compared with the offline Telegram sample. This does not verify a phone or the live site.

```sh
# JVM tests.
./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:testDebugUnitTest --quiet
# Narrow a run by appending --tests '<fully-qualified test class>'.

# In an orb, stop any preview and disconnect other adb devices first. Use fresh directories.
scripts/emulator/build-pair.sh .amp/in/orb-backup/apks
scripts/emulator/run-pair.sh .amp/in/orb-backup/apks .amp/in/orb-backup/results --suite

# Upstream hook boundary, repository rules and dependency tooling.
./scripts/telegram-hook-guard.sh
./scripts/nativedo_lint.py
python3 -m unittest discover -s scripts/tests -t scripts/tests
./scripts/telegram-deps.sh --verify
```

`--verify` checks dependency stamps; an unstamped populated tree is unverified,
not proof of a matching or mismatching pin.

[PR checks](.github/workflows/pr-checks.yml) run NativeDo lint, the Telegram hook guard
and the Python tooling tests on every pull request, including docs-only changes. They
need full Git history for the subtree pin, but do not download native dependencies or
run Gradle. Start the [Android test and release workflow](.github/workflows/ci.yml)
manually from the Actions tab.

</details>

## License, third-party code and disclaimer

NativeDo's own code is licensed under **GPL-2.0-or-later**. The full license text is
in [LICENSE](LICENSE).

This project is not affiliated with, endorsed by, or sponsored by Telegram. It does
not use Telegram's name or trademarks as its own; "Telegram" appears only to name the
upstream Android UI source this client builds on. That source is the
[DrKLO/Telegram](https://github.com/DrKLO/Telegram) subtree under
`apps/android/telegram`, distributed under GPL-2.0-or-later; its license text stays at
`apps/android/telegram/LICENSE`.

Third-party dependencies declared in `apps/android/nativedo/build.gradle`, and the
libraries vendored by the Telegram subtree, keep their own licenses. See
[THIRD_PARTY.md](THIRD_PARTY.md). Native libraries and other bundled components carry
their own notices from their upstream projects.

NativeDo is an unofficial client for linux.do, provided "as is", without warranty of
any kind. Use it at your own risk and follow linux.do's rules. linux.do is a
third-party service and is not part of this project.
