# Testing and evidence scope

Commands live in [README](../README.md#checks). This page defines the method,
not today's verdict. A historical passing run proves only the build and scenario
it exercised; it is not a current guarantee.

## Choose the gate

**Active `:nativedo`:** the
[host harness](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/harness/UpstreamUiHarness.kt)
boots production screens under Robolectric native graphics. `FakeDiscourseSite`
serves fixtures through MockWebServer and the real API/mapping path. Generated
shadows replace upstream native methods; assertions guard against tgnet/database
initialization. This checks wiring, state and host rendering, not a real device
or linux.do accepting the same requests or timing independence.

The release APKs (arm64-v8a, armeabi-v7a, x86_64 and universal) are built
by CI and uploaded as unzipped artifacts for physical-device installation; the
host harness does not replace that device pass.

## Retain contracts, not implementation mirrors

Prefer the shipped flow end to end. Before implementation, name the failure modes
and choose inputs that distinguish correct behavior from plausible wrong behavior.
Isolation is reserved for a race, persistence/account isolation, wire round-trip,
error/retry or accessibility contract the E2E path cannot reach. Constants, getter
round-trips and private call-order assertions do not earn permanent tests.

For asynchronous work, wait for the named request/state transition; arbitrary sleeps
or one looper drain can hide a race. Failed full runs stay failed even if focused
reruns pass. Separate unmodified-baseline evidence from a suspected regression.

### Simulated time

The harness pauses the frame clock, so an animation is where a test left it and nothing
ends behind its back. `idle()` runs what is due and never moves the clock;
`idleClock(ms)` moves it by exactly that; `frame(n)` steps frames. `await` costs one
frame per look and ends on a screen that has arrived and is laid out, but it does not
wait for other animations: give a sheet, a pane change or a fade its time before
asserting on where it ends. A view that asked for a layout holds ordinary messages
back until the next frame, and a list takes changed rows on that frame too, as on a
device. Look at a passing note with `awaitNote` while it is up.

An exception that nothing caught fails the test that caused it. Upstream's own handler ends
the process there, which loses the rest of the suite without naming a cause.

The harness is a JUnit rule and cleans up after a failing test as well: it ends slides
left running, puts the theme back and lets the workers finish. A static of ours or of
upstream's that a test changes belongs in that cleanup, not at the end of the test,
which a failure never reaches. Reset such an object's state instead of replacing the
object, because other singletons keep their registrations with it.

The fake site logs each request it has no answer for. A test that waits in vain usually
names its cause there.

## Emulator flows

The `emulator` workflow runs the built app on an x86_64 system image, against
[a fake site](../scripts/emulator/fake_site.py) on the runner that no request leaves.
[Each flow](../scripts/emulator/flows.py) is one thing a reader does, by touch alone,
in an emulator of its own. It runs on pushes to `emulator-trial`, not on every change.

A flow fails when a step does not come about, when the site did not receive exactly
what the reader sent, and whenever the app crashes, wherever that happens. Its artifact
holds screenshots, a recording of the first three minutes, the requests and both logs.

A flow that has only ever passed proves little. Where a build from before the fix still
exists, the same flow runs on it too and has to stop at the step the fix is about. Give
a new flow such a run when there is one, and name the step, not just any failure.
Only a failure that comes about every time makes such a run: the old blank screen after
a login needed the login to end while its page slid in, which seven tries often miss, so
that one is held by `SessionGateTest` instead.

The emulator renders in software at about ten frames a second. It finds crashes, lost
text, wrong screens and races between an answer and a screen that left; it says nothing
of smoothness. Lists' rows carry no text there, so a flow taps a place and learns from
the site which topic was opened. What linux.do itself accepts is still for the live-site
pass below.

## Device and live-site acceptance

Select affected states rather than repeat a universal checklist: light/dark and
loading/error/offline states for visuals; system/emoji keyboard and navigation
modes for composer/insets; minimize/restore/Back for browser/viewer changes;
recreation/account switch/challenge for session and persistence changes.

Real IME windows, GPU blur, animation pacing and gesture feel need an emulator or
device pass appropriate to the claim; an emulator is not physical-device evidence.
Real cookies/Cloudflare and server permissions need the live-site flow. A host fixture
cannot prove plugin availability or account authorization. Physical-device-specific
claims require physical hardware. Do not perform live writes or destructive device
state changes without authorization; preserve the user's account/session state.

## Where evidence goes

Report the command, build identity, scenario, result and limits with the change
(thread/PR/CI), attaching the decisive screenshot, recording or log. Keep committed
goldens and fixtures where tests already own them. If a lasting finding changes a
design or contract, update that page in place; do not paste the run transcript into it.

`.amp/in/artifacts/` is ignored local review storage, **not** a durable Git archive.
Share needed evidence before disposing of scratch output; deleting untracked output
does not preserve it in Git. There is no mandatory append-only verification document
or raw-artifact archive. Removing such Markdown logs does not remove the requirement
to execute and honestly report verification.
