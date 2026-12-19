# Player

Constellarr TV plays the library directly from Jellyfin and requests the original file by default.

## Engine Seam

`app.constellarr.tv.player` is the only package allowed to import a video player library (`org.videolan.libvlc.*` is confined to `VlcEngine.kt` and `VlcFontCache.kt`). Feature screens interact solely with `VlcEngineView`, `PlaybackEngineHandle`, `EngineCallbacks`, `PlaybackReporter`, `VlcFontCache`, and `videoProblemOnThisDevice`, speaking seconds everywhere.

### libVLC 3 Adapter (`VlcEngine.kt`)

The app uses the stable libVLC 3 line (`libvlc-all` 3.7.8, a snapshot of VLC's 3.0 branch that reports itself as 3.0.25). The libVLC 4 preview on Maven Central (`4.0.0-eap29`) cannot be used for this app: over HTTP it does not trust a Matroska file's seek index, so a resume or seek reads the file from the start up to the target (minutes without a picture, memory growing until Android kills the app), a seek after a resume lands at the wrong position, and on a MediaTek TV its decoder froze on almost every seek. Check all three on real hardware before moving to a 4.x build.

- Configures `--network-caching=1500` for smooth LAN/VPN streaming, `--avcodec-fast` to speed up software decoding, and optional `--aout=audiotrack` when HDMI audio passthrough is enabled in Account settings.
- Sets `--prefetch-seek-threshold` to 1 MiB. libVLC reads on to reach data that lies ahead of what it has downloaded only when that data is closer than this; beyond it, it drops the connection and sends a new HTTP request. Its default is 16 kB. A film with many audio tracks has more than that between two frames of the track that plays (ten unused E-AC-3 tracks put 38 kB there), so libVLC sent about four requests a second at 0.2 s each and could not keep up with playback for the first 20 seconds. Reading 1 MiB on a home network is quicker than one new request.
- Redacts any `scheme://...` URL from error messages via `redactStreamUrls` so Jellyfin `ApiKey` tokens never leak.
- Routes HTTP(S) media and external subtitle fetches through a loopback-only `LocalStreamProxy` backed by OkHttp with redirects disabled and standard TLS certificate validation; libVLC never receives the Jellyfin `ApiKey` directly and never follows upstream redirects.
- Applies `startPositionSeconds` once on load as the `:start-time` media option, seeks to the exact position rather than the nearest keyframe (`setTime(ms, false)`), handles unknown-duration containers via position fraction, and rejects untrusted certificate prompts by default.
- Maps libVLC's integer track ids and `Title - [Language]` names to `PlayerTrack` (`mapVlcTracks`), filtering the synthetic `-1` "Disable" subtitle track so the UI renders its own `Off` option. Until the viewer has chosen, libVLC's choice stands: the file's default flags, and external subtitles, which libVLC selects as it adds them.
- Remembers track choices on the TV (`TrackPreferences.kt`, `TrackMemoryStore.kt`). In a series, the last audio and subtitle choice (or Off) applies to every episode, matched by language and kind (forced, SDH, commentary) since track numbers differ between files. Elsewhere, the subtitle choice is remembered for the language being spoken. Jellyfin's stream details, lined up with libVLC's tracks by order when the counts and languages agree, supply the language and a readable name where libVLC has none, as for external subtitles. Until the viewer picks a track during playback, the remembered choice is applied again as libVLC adds tracks.
- Attaches the video views on the activity's start and detaches them on its stop. libVLC lets go of the surface when the activity stops (TV standby, the Home button) and does not take it back by itself; without this the film came back as sound over a black screen. A paused libVLC decodes nothing new for the surface it gets back, so the adapter seeks to the current position once the video track is selected again, which puts the frame on screen.
- Reports a seek made while paused. libVLC 3 sends time events only while it plays, so such a seek never reached `onProgress` and the resume point stored on exit was the position before the seek. `PausedSeekClock` holds the target until libVLC sends a time of its own, or reports it when libVLC finishes buffering or pauses without having played.
- Tears a player down on its own thread (`VlcTeardown`). `MediaPlayer.stop()` waits for libVLC's input and decoder threads; on the main thread a stalled stream turned that wait into a frozen screen and an ANR. The next player waits up to 4 seconds for the previous one to let go of the hardware decoder.
- Does not switch the display refresh rate. 24 fps content on a 60 Hz output is shown with 3:2 pulldown.

### Playback info

Select **Playback info** beside Quality, or press **Info** on a remote that sends it to the app. The panel stays open as the controls fade and across quality changes. Back dismisses it without stopping playback. Track and quality drawers temporarily cover it.

- **Original file** uses Jellyfin's video stream metadata. On a hybrid Dolby Vision file the player also identifies the compatible base layer that libVLC 3 uses. This does not confirm the panel's active HDR mode.
- **Now playing** uses the selected libVLC tracks. Coded dimensions can include padding. A converted stream never inherits a missing video format from the original. The conversion reason describes the choice made in Constellarr. Audio channels describe the track, and passthrough describes the request to libVLC. The receiver's actual signal and the active hardware decoder are unavailable through the binding.
- Network measures stream and subtitle payload bytes read by the local proxy over the last sampling interval. A buffered player may read nothing for several seconds. The frame counts come from libVLC for this playback session. Sampling runs once a second while the panel is visible and the activity is started.
- **TV support** shows the highest resolution and its highest advertised refresh rate, HDR formats, common hardware video decoders and Android audio decoders. These are capabilities reported by Android, which can omit formats supported by the TV. Codec listings do not guarantee support for every profile, resolution or connected sound system.

### Subtitle Fonts (`VlcFontCache.kt`)

libVLC 3 draws subtitles through fontconfig, which scans every system font the first time it runs. On a slow TV that takes about a minute, and a player started meanwhile shows nothing until the scan ends. `MainActivity` starts the scan in the background at app start; `PlayerScreen` waits for `VlcFontCache.ready` and shows "Getting the player ready" if playback is requested before it finishes. Once the cache exists the check is instant.

### Patched libVLC (`tools/libvlc`)

Release builds carry libVLC with seven patches. All were reproduced, measured, and verified on a Philips 55PUS7354 (MediaTek MT5887, Android 12, 2 GB of RAM); VLC carries none of them as of libVLC 3.7.8, and its development branch builds every MP4 index up front as well.

1. **Decoder size limits** (`0001`). MediaTek hardware decoders show 10-bit HEVC larger than 1920×1088 as coloured noise across the picture when its width is not a multiple of 32 (3832×1600, for example). Screenshots look fine, because only the hardware video plane is wrong. The cause is that VLC never passes `max-width` and `max-height` to MediaCodec, so these decoders run without adaptive playback. ExoPlayer has always set both keys.
2. **MP4 indexes built when a track is selected** (`0002`). VLC's MP4 demuxer builds a chunk and sample index for every track when it opens a file, and over HTTP it then walks all of them to work out how the tracks are interleaved. A film muxed with one sample per chunk, 8 audio tracks and 44 subtitle tracks has 2.5 million chunks: 319 MB of native heap and four seconds of work before the first frame, of which only the video track and one audio track are needed. On a 2 GB TV that pushed Android into killing other processes (16 in the first 30 seconds) and playback stuttered for 20 seconds. With the patch a track gets its indexes when it is selected and loses them when it is unselected: 119 MB, no kills. Switching audio or subtitles still works, at the cost of building one index (well under a second).
3. **Subtitle visible sizing and 1080p Android SPU canvas cap** (`0003`). `substext.h` previously copied coded dimensions (`1920×1088` on 1080p H.264) instead of visible dimensions (`1920×1080`), triggering a ~165 ms `swscale` bicubic rescale on every SRT cue. On 4K video, `video_output.c` also rendered subtitles at 3840×2160 even on 1080p Android TV UI surfaces, forcing 2× CPU upscaling of 1080p Blu-ray PGS bitmaps (~300–510 ms). The patch uses visible dimensions in `substext.h` and caps the Android direct-rendered subtitle canvas at 1920×1080 (preserving aspect ratio) so Hardware Composer handles 4K panel scaling for free.
4. **Fast RGBA SPU scaling and off-vout-thread pre-rendering** (`0004`). Adds a single-pass fixed-point SWAR bilinear RGBA scaler (`SpuScaleRgbaBilinear`, ~5–7 ms vs ~250 ms for `swscale` on 4K scope PGS) and pre-renders static text cues (under a dedicated `text_lock`) and RGBA bitmap scaling on the SPU decoder thread during the 500 ms lead time before `i_start`.
5. **FreeType glyph cache and division-free RGBA blending** (`0005`). Adds a 2-way set-associative refcounted glyph + stroked-outline bitmap cache (reusing the outline bitmap for shadows), reuses HarfBuzz font/buffer handles, decodes valid UTF-8 directly to UCS-4, uses `memset` for background clears, and replaces per-pixel runtime divisions on 32-bit ARM with a bit-exact 24-bit reciprocal table. Cuts FreeType cue rasterization from ~90 ms to ~10–14 ms.
6. **libass and PGS decoder optimizations** (`0006`). Replaces runtime divisions in `libass` `RegionDraw` with alpha-skip fast paths and a 24-bit reciprocal table, skips redundant `ass_render_frame()` calls and pre-renders static ASS cues on the SPU decoder thread, stamps a monotonic render generation on region pictures so animated ASS (`\fad`, karaoke) updates cleanly on Android, and pre-swizzles a 256-entry palette LUT in `avcodec/subtitle.c`.
7. **Asynchronous Android subtitle uploader and write-only fast blit** (`0007`). Caps the Android subtitle surface at 1920×1080, releases video frames (`ReleaseAtTime` / `Release`) before subtitle work, replaces read-modify-write `filter_Blend` onto write-combined Gralloc buffers with write-only row `memcpy` (1.0–1.5 ms vs 14–58 ms), tracks up to four per-buffer dirty rects, and moves `ANativeWindow_lock`, clear, blit, and `unlockAndPost` onto a dedicated latest-wins `android-sub` worker thread. Across 1080p and 4K SRT, ASS, and PGS benchmarks on the Philips 55PUS7354, subtitle-induced frame drops fell from 17–37% to 0.0% and vout-thread spikes dropped from 289–568 ms down to 3–8 ms.

- `tools/libvlc/patches/` holds the patches. `tools/libvlc/build.sh` builds libVLC for `armeabi-v7a` and `arm64-v8a` from VideoLAN's sources with them, inside VideoLAN's build images, and writes `app/libs/libvlc-all-<version>-constellarr.aar` (git-ignored). The `x86` and `x86_64` libraries in that AAR are the published ones.
- Gradle uses that AAR when it exists and the published `libvlc-all` otherwise, so emulator work and CI checks need no libVLC build. `-PrequirePatchedLibvlc=true` fails the build when the AAR is missing; the release workflow builds the AAR and passes that flag.
- Two clean builds of the same sources differed only in build metadata (time, host, revision id) and, on `arm64-v8a`, in where the linker places string constants, so a rebuild is the same code as the build that was tested on a TV.
- To move to another libVLC version, change `libvlc` in `gradle/libs.versions.toml` and the version, libvlcjni commit, build images and AAR checksum at the top of `build.sh`, then rebuild. Drop a patch once VLC carries it.

## Stream Resolution & Progress Reporting

1. Constellarr hands the TV a Jellyfin session (`GET /api/v1/playback/session`) and item ID (`GET /api/v1/movies/{id}/playback` or `GET /api/v1/tv/{id}/episodes/{episodeId}/playback`).
2. When Jellyfin Quick Connect is off (`409 passwordRequired`), the TV prompts once for the user's Jellyfin password (`POST /api/v1/playback/session`) without storing it.
3. Original file playback uses `/Videos/{id}/stream?static=true` with `ApiKey` and external subtitle slaves. Server transcoding (`20 Mbps`, `8 Mbps`, `3 Mbps` HLS) is chosen explicitly from the Quality drawer or offered by one of the notices below.
4. Both requests name the media source and ask for no subtitle (`SubtitleStreamIndex: -1`, which Jellyfin honours only beside `MediaSourceId`). Otherwise Jellyfin burns the account's default subtitle into a converted stream, and before it starts it copies every subtitle track out of the file, which holds a large film back for minutes. A converted stream therefore carries no embedded subtitle tracks; external subtitle files still load.
5. `PlaybackReporter` serializes `/Sessions/Playing`, `/Progress`, and `/Stopped` reports one at a time with a 10-second timeout, reporting only clock samples from the engine and applying the 30-second end-of-film rule to distinguish completion from a dropped stream. The libVLC adapter supplies the sample for a seek made while paused (see above).

## When the Original Would Not Play Properly

The original file stays the default. The player offers the converted stream, and never switches to it by itself, in three cases:

- **No hardware decoder.** Before starting, `videoProblemOnThisDevice` (`VideoSupport.kt`) compares the file's video codec and size, as Jellyfin reports them, with the device's hardware decoders. Video above 1280×720 without one would stutter or stay black in libVLC's software decoder (AV1 or VC-1 on many TVs).
- **Dolby Vision without a fallback layer** (Jellyfin `VideoRangeType` `DOVI`). libVLC decodes the picture without the Dolby Vision colour data, which leaves it green and purple. Files with an HDR10, HLG or SDR layer play from that layer.
- **A failure or a stall.** libVLC reports `Playing` before the first frame, so the loading state ends only when the clock moves. When libVLC reports an error, or the clock has not moved 45 seconds after a start or seek (`PLAYBACK_STALL_TIMEOUT_MS`), the player releases the engine and shows "This file did not play on this TV" instead of spinning.

The first two show a notice with "Play converted stream (8 Mbps)" and "Play the original anyway" before anything plays. The device check only looks at what it can know in advance: an unknown codec or size passes, and the failure notice covers a file that then does not play.

## Known Limits

- The first two to four seconds after a start can drop frames while audio and video settle.
- Start and seek times are libVLC's. On the Philips 55PUS7354 over Wi-Fi a 4K film showed its first frame 4.4 to 6.3 seconds after "Resume" (about 2 to 3 seconds to open the file, then the decoder start and the 1.5-second buffer), and a 10-second skip moved again after 1.6 to 2.1 seconds.
- An MP4 with its index at the end of the file is read to that index first. A long film with many tracks has about 25 MB of it, which is three seconds on that TV's Wi-Fi.
- On the same TV, leaving the player holds the last frame for about two seconds (seven in a debug build) while Compose takes the player screen apart and builds Home again.
- A converted stream takes 10 to 15 seconds to start, because Jellyfin has to start its encoder.

## Hardware Acceptance Checklist

Emulators decode video in software without real HDMI audio paths. Verify these on physical Android TV hardware (e.g. Google TV Streamer, Chromecast with Google TV, Nvidia Shield, or Sony/TCL/Philips Google TV), with at least one MediaTek-based TV among them:

- Open Playback info with the D-pad, pause, seek and switch from Original to Converted. The file and TV details stay distinct from the stream. Check the TV's own HDR indicator separately. Back closes the panel while the film continues.
- H.264 MP4 and HEVC 10-bit MKV play directly without server transcoding. AV1 MKV plays directly where the device has an AV1 hardware decoder and shows the conversion notice where it does not.
- 4K HEVC whose width is not a multiple of 32 (3832×1600) shows a clean picture on the TV panel itself, not only in a screenshot.
- Dolby Vision with an HDR10 layer plays in the right colours; Dolby Vision without one shows the conversion notice, and the converted stream starts within about 15 seconds.
- DTS, DTS-HD, and TrueHD audio tracks play (and passthrough works with AVR/soundbars when enabled).
- SRT, styled ASS, and PGS subtitles render cleanly and toggle on/off.
- 4K HEVC remuxes resume and seek in under 2 seconds on LAN.
- 23.976fps / 24fps content plays without dropped frames after the first seconds.
- Back during playback and during a stalled start returns at once, with no frozen screen.
- Resume position, watched completion, and Up Next episode transitions sync back to Jellyfin.
- Untrusted certificates are rejected; valid HTTPS certificates play cleanly.
- One hour of playback stays in sync without unbounded memory growth.
