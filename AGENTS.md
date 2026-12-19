# Constellarr TV

## What we are building

The Android TV and Google TV client for Constellarr. It talks to one Constellarr
server and to the Jellyfin server behind it: Home (Continue watching, Next up,
Recently added, active downloads), Library (Movies and TV), Search, Playback,
Explore and Requests, and Downloads, all built for 10-foot D-pad navigation.

Mobile and TV are companion apps. People use them to find and watch media,
request titles, review and approve requests, and monitor activity. All
configuration and maintenance belong exclusively in the main Constellarr web
app, even for administrators. This includes all Constellarr Cloud settings
and individual personalization choices. Companions can show recommendations
already enabled in the main app. The one acquisition exception is choosing a
release manually. Authorized viewers can search, review and confirm a specific
release using the server's existing configuration.

Playback uses libVLC behind a `PlaybackEngine` seam and plays the original file
from Jellyfin whenever the device can decode it. Server transcoding is an
explicit fallback, never the default.

## Decisions

- Native Android TV in Kotlin with Jetpack Compose for TV
  (`androidx.tv:tv-material`), Navigation Compose, OkHttp, Coil 3, and
  `kotlinx.serialization`.
- Design language: `Constellarr/docs/DESIGN.md` (dark-only `#0a0a0b` canvas,
  neutral chrome, `#ff9f0a` signal orange for live work and progress, shared
  status vocabulary, tabular figures).
- Credentials live in Android Keystore via `EncryptedSharedPreferences`.
  Requests carrying tokens or passwords never follow redirects, and plain
  `http://` to non-private hosts requires explicit confirmation before sending
  secrets.
- Live updates use `GET /api/v1/events` (SSE) with automatic polling fallback
  when the stream is down.
- Distribution for V1 targets signed GitHub Release APKs (ABI-split + universal)
  for Obtainium and sideloading, with an Android App Bundle (`.aab`) and Play
  TV manifest compliance ready for Google Play.

## Layout

```
app/src/main/java/app/constellarr/tv/
  core/theme/      design tokens mirrored from Constellarr
  core/api/        typed Constellarr & Jellyfin API clients and SSE parser
  core/session/    encrypted connection storage, auth/permission state, live SSE
  core/ui/         Marquee 10-foot Compose for TV design system
  player/          PlaybackEngine seam, libVLC adapter, Jellyfin progress reporter
  feature/         onboarding, home, library, search, explore, downloads, player
  navigation/      top tab bar shell and route graph
tools/libvlc/      build script and patches for the libVLC that releases carry (docs/PLAYER.md)
docs/              lasting documentation (ARCHITECTURE.md, PLAYER.md, DEVICES.md)
```

- Only `player/` imports a video player library.
- Stream URLs carry Jellyfin access tokens: never log them, put them in errors,
  or pass them in navigation routes.
- Render explicit loading, empty, offline, forbidden, and error states. Never
  show placeholder or invented data.
- Confirm manual downloads, requests and approval decisions before submitting them.

## Issue tracking

- Tasks and bugs live in Plane (workspace `constellarr`, project `Constellarr` / `CONST`),
  tagged `tv`. File server-side needs in the same project with the `core` label.
- Use `ready` for issues clear enough to start without asking and `needs-input` when an
  owner decision is needed. Move an issue to `In Progress` when starting, reference the
  issue ID (e.g. `CONST-12`) in commits or PRs when relevant, and move it to `Done` with
  a comment linking the change after merging.

## Public repository rules

- Keep credentials, personal server details, private repository content, and
  real user data out of committed files, fixtures, screenshots, and logs.
- Keep temporary plans, checklists, scratch notes, and status logs untracked.

## Verification

- `./gradlew testDebugUnitTest lintDebug assembleDebug` must pass before work
  is complete.
- Verify UI and D-pad flows in an Android TV emulator or on real TV hardware.
  Playback codecs, passthrough, HDR, and frame-rate switching are verified on
  real Android TV hardware.
