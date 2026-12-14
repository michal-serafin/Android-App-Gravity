# History

Gravity Launcher was built over 13–14 December 2026 in a series of sessions with Claude Code.
The work was not committed step by step, so the repository starts with one commit holding the
state after those sessions. This file records the order in which things were done.

## 13 December 2026

- Project setup: Kotlin, AGP 9, compileSdk 37, own physics engine (`PhysicsWorld`) with an
  impulse solver, spatial grid and substeps.
- Home screen with pages, dock and widgets; gravity mode where icons fall with the phone's tilt,
  collide, can be thrown and frozen; positions kept until the screen locks.
- App drawer as a "basket" with gravity, color categories and search (POCO / HyperOS style).
- Optional navigation gestures through an accessibility service, for Xiaomi / POCO / Redmi phones
  that force 3 buttons with a third-party launcher; safety tile and job so the user is never left
  without navigation.
- Own recent-apps screen with live previews.
- Haptics with durations in ms; English UI with optional Polish.
- Android 8.0+ compatibility (`Compat` helpers, SDK guards, themes for API 26–28), release
  signing, install scripts (`tools/install.ps1`, `tools/install.sh`) and README.
- Dual apps (MIUI XSpace) open without the chooser for main-profile apps.
- Recents: less lag, fewer "ghost" frames, no drawer flash.
- Drawer: icon-size slider (60–150 %).
- Setup without the accessibility service: only "default home" is required; gestures are
  offered only on phones that need them. Quick guide on first start and in Settings.
- Drawer physics overhaul: hard non-overlap contacts, sleeping bodies as static friction,
  no jitter, 10 % bounciness, 17.5 % gravity; fixed icons piling into each other after switching
  from a color category to "All".

## 14 December 2026

- Widgets in gravity mode are rotating boxes (oriented-box collisions, corner wall contacts).
- Recents: wait for the target app to draw before fading out (fewer ghosts).
- A grabbed widget hangs from the finger like on a nail and swings like a pendulum.
- Widget catalog with live previews grouped by app, with search; app picker as an icon grid
  with search and multi-select.
- Taps on widgets work in gravity mode; widgets get their size when bound (no more too-small
  content in a normal frame).
- Widget resize offers every size that fits anywhere on the page, so the original size is
  always reachable.
