# Constellarr TV

The Android TV, Google TV, LG webOS, and Samsung Tizen client for [Constellarr](https://github.com/IvanPopov200/Constellarr).

Browse and play your library from the couch with 10-foot D-pad navigation: **Home** (Continue watching, Next up, Recently added, active downloads), **Library** (Movies and TV), **Search**, **Playback**, **Explore & Requests**, and **Downloads**.

TV clients are companions. Configure and maintain Constellarr, including Cloud and personalization, in the main app. Home and Explore show suggestions when already enabled. Requests support individual seasons or a whole series, and approvals use the server's saved defaults. Authorized viewers can choose a release manually, review its quality, size and any rejection reasons, then confirm a download. Downloads and subtitle activity are read-only.

[LG and Samsung setup](docs/WEB_TV.md) covers the dedicated TV endpoint and Store and Full editions. Store editions focus on library playback. Full editions include Explore, requests, manual release selection and activity monitoring.

Android playback uses libVLC behind a `PlaybackEngine` seam and plays the original file from Jellyfin whenever the TV can decode it. Server transcoding is an explicit fallback, never the default.

## Install & Updates (Obtainium)

Until Google Play Store TV distribution is live, releases are published as signed APKs on GitHub Releases (`arm64-v8a`, `armeabi-v7a`, and `universal`) along with a Play-ready `.aab`.

1. Install [Obtainium](https://github.com/ImranR98/Obtainium) on your Android TV / Google TV device.
2. Add a new app with the repository URL:
   ```
   https://github.com/IvanPopov200/Constellarr-tv
   ```
3. Obtainium tracks GitHub Releases automatically and picks the matching ABI APK (or select `constellarr-tv-<version>-universal.apk` if unsure).
4. Alternatively, download an APK from the [Releases](https://github.com/IvanPopov200/Constellarr-tv/releases) page and sideload via the Downloader app or `adb install`.

## Connecting

Open Constellarr TV and enter the address of your Constellarr server (a LAN IP or VPN hostname such as `http://192.168.1.10:8080`, not `localhost`).

The fastest way to sign in on a TV remote is **Pairing code**:
1. Open your Constellarr web app on a phone or computer.
2. Go to **Settings → Connect a phone** and click **Show pairing code**.
3. Enter the code on your TV.

You can also sign in with a local password, Jellyfin account (when enabled on the server), or an API token.

## Development

Requires JDK 17 and the Android SDK.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

A build uses the published libVLC unless `tools/libvlc/build.sh` (needs Docker) has produced the patched one. Builds meant for a real TV should carry the patched library: without it some 4K files show as noise on MediaTek TVs, and MP4 films with many audio and subtitle tracks start slowly and take hundreds of megabytes of memory. [docs/PLAYER.md](docs/PLAYER.md) has the details.

See:
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module map, SSE live sync, security & permissions
- [docs/PLAYER.md](docs/PLAYER.md) — `PlaybackEngine` seam, libVLC adapter and its patched build, conversion notices, reporting rules, hardware acceptance
- [docs/DEVICES.md](docs/DEVICES.md) — running on an Android TV emulator or real TV hardware over ADB
- [docs/WEB_TV.md](docs/WEB_TV.md) — LG webOS (`.ipk`) and Samsung Tizen (`.wgt`) packaged web TV app, dual store/full flavors, and official store submission notes

## Release Builds

Tagged releases (`v*`) are built and published by `.github/workflows/release.yml`, which first builds the patched libVLC from source. Configure these repository secrets to sign release APKs and bundles:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded JKS/PKCS12 keystore
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

## License

The source code is subject to the terms of the [Mozilla Public License, version 2.0](LICENSE).
The patches in `tools/libvlc/patches/` change VLC and keep its license, LGPL-2.1-or-later.

Issues and pull requests are welcome. By contributing, you agree to release your
changes under the same license.
