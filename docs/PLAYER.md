# Player

Constellarr TV plays the library directly from Jellyfin and requests the original file by default.

## Engine Seam

`app.constellarr.tv.player` is the only package allowed to import a video player library (`org.videolan.libvlc.*` is confined to `VlcEngine.kt`). Feature screens interact solely with `VlcEngineView`, `PlaybackEngineHandle`, `EngineCallbacks`, and `PlaybackReporter`, speaking seconds everywhere.

### libVLC 4 Adapter (`VlcEngine.kt`)

- Configures `--network-caching=1500` for smooth LAN/VPN streaming and optional `--aout=audiotrack` when HDMI audio passthrough is enabled in Account settings.
- Redacts any `scheme://...` URL from error messages via `redactStreamUrls` so Jellyfin `ApiKey` tokens never leak.
- Routes HTTP(S) media and external subtitle fetches through a loopback-only `LocalStreamProxy` backed by OkHttp with redirects disabled and standard TLS certificate validation; libVLC never receives the Jellyfin `ApiKey` directly and never follows upstream redirects.
- Applies `startPositionSeconds` once on load, handles unknown-duration containers via position fraction, filters libVLC's synthetic `-1` "Disable" subtitle track so the UI renders its own `Off` option, and rejects untrusted certificate prompts by default.
- Requests display frame-rate matching (`Surface.setFrameRate`) on API 30+ where supported.

## Stream Resolution & Progress Reporting

1. Constellarr hands the TV a Jellyfin session (`GET /api/v1/playback/session`) and item ID (`GET /api/v1/movies/{id}/playback` or `GET /api/v1/tv/{id}/episodes/{episodeId}/playback`).
2. When Jellyfin Quick Connect is off (`409 passwordRequired`), the TV prompts once for the user's Jellyfin password (`POST /api/v1/playback/session`) without storing it.
3. Original file playback uses `/Videos/{id}/stream?static=true` with `ApiKey` and external subtitle slaves. Server transcoding (`20 Mbps`, `8 Mbps`, `3 Mbps` HLS) is chosen explicitly from the Quality drawer or offered after a failure (e.g. DVD/Blu-ray folders).
4. `PlaybackReporter` serializes `/Sessions/Playing`, `/Progress`, and `/Stopped` reports one at a time with a 10-second timeout, reporting only real engine clock samples and applying the 30-second end-of-film rule to distinguish completion from a dropped stream.

## Hardware Acceptance Checklist

Emulators decode video in software without real HDMI audio paths. Verify these on physical Android TV hardware (e.g. Google TV Streamer, Chromecast with Google TV, Nvidia Shield, or Sony/TCL Google TV):

- H.264 MP4, HEVC 10-bit MKV, and AV1 MKV play directly without server transcoding.
- DTS, DTS-HD, and TrueHD audio tracks play (and passthrough works with AVR/soundbars when enabled).
- SRT, styled ASS, and PGS subtitles render cleanly and toggle on/off.
- 4K HEVC remuxes seek in under 2 seconds on LAN.
- 23.976fps / 24fps content triggers smooth playback without judder.
- Resume position, watched completion, and Up Next episode transitions sync back to Jellyfin.
- Untrusted certificates are rejected; valid HTTPS certificates play cleanly.
- One hour of playback stays in sync without unbounded memory growth.
