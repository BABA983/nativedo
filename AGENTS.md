# NativeDo

A native linux.do (Discourse) client that runs Telegram's Android UI without Telegram's service.

- In `apps/android/telegram`, find the largest UI unit that works without Telegram services. Reuse its
  layout, gestures, animations and lifecycle instead of redrawing it or copying a page.
- Compose public components directly in `apps/android/nativedo`. Use one-line `NativeDoHooks` calls for host access.
- If neither works, expose only the needed private UI method as `protected final` or `public final`
  (`static` stays static). Append `// NativeDo: reuse <reason>` to its declaration. Keep its body unchanged.
- Keep business logic outside the pinned subtree. Never bypass access with reflection or require a Telegram
  account, network stack or database.
- Isolate each upstream change in a reversible commit. Run the hook guard and affected tests; check the
  upstream canary before upgrading the pin.
- linux.do decides permissions and content. A Cloudflare challenge is not a logout. Never replay a write
  automatically, and never log cookies, tokens or request and response bodies.
- Name the failure modes before fixing them. Test business rules with plain JUnit, Android APIs in
  `src/androidTest` against the isolated `.fixture` APK, and shipped screens with `scripts/emulator`
  and `FakeSite`. Distinguish JVM, TinyDroid, Android device and live-site results.
- One Gradle command at a time:
  `./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:testDebugUnitTest --quiet --tests '<class>'`
- `scripts/nativedo_lint.py` and `scripts/telegram-hook-guard.sh` check the rest; their messages say what to do.

Domain references:

- `contracts/discourse/endpoints.md`: linux.do's routes. Look a route up here; keep `fixtures/discourse` in step.
- `docs/code-layout.md`: where a change belongs.
- `docs/reading-state.md`: how reading, session and offline state behave, and why.
