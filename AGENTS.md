# NativeDo

A native linux.do (Discourse) client that runs Telegram's Android UI without Telegram's service.

- Our code is `apps/android/nativedo`. `apps/android/telegram` is pinned upstream: the only edits allowed
  there are one-line `NativeDoHooks` calls.
- Before building UI, find how upstream does it in the pinned source and reuse that component, with its
  lifecycle. Do not redraw or wrap it.
- linux.do decides permissions and content. A Cloudflare challenge is not a logout. Never replay a write
  automatically, and never log cookies, tokens or request and response bodies.
- Test the shipped screen with `UpstreamUiHarness` and `FakeDiscourseSite`. Name the failure modes before
  you write the fix. A host test is not a device or live-site pass; say which one you ran.
- One Gradle command at a time:
  `./apps/android/telegram/gradlew -p apps/android/telegram :nativedo:testDebugUnitTest --quiet --tests '<class>'`
- `scripts/nativedo_lint.py` and `scripts/telegram-hook-guard.sh` check the rest; their messages say what to do.

Domain references:

- `contracts/discourse/endpoints.md`: linux.do's routes. Look a route up here; keep `fixtures/discourse` in step.
- `docs/code-layout.md`: where a change belongs.
- `docs/reading-state.md`: how reading, session and offline state behave, and why.
