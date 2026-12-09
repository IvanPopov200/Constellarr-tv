# LG Seller Lounge UX Scenario — Constellarr TV

This document is ready to attach as the **UX Scenario** when submitting **Constellarr TV (Store Edition)** to the **LG Seller Lounge** (`seller.lgappstv.com`).

---

## 1. Application Metadata

| Field | Value |
| --- | --- |
| **App Name** | Constellarr TV |
| **App ID** | `app.constellarr.tv` |
| **Vendor** | Constellarr |
| **App Type** | Packaged Web App (`.ipk`, unsigned — signed by LG during Seller Lounge ingestion) |
| **Build Flavor** | Store Edition (`VITE_STORE_EDITION=true`, strict Bring-Your-Own-Media client) |
| **Design Resolution** | `1920x1080` (16:9 Landscape, Overscan-safe margins: `96px` horizontal, `56px` vertical) |
| **Target webOS Versions** | webOS 6.0+ primary; Chromium 68 / ES2017 transpiled build compatible with webOS 5.0+ (2020 models) |
| **Manifest Flags (`appinfo.json`)** | `disableBackHistoryAPI: true`, `handlesRelaunch: true`, `supportTouchMode: "none"`, `requiredACG: []`, `bgColor: "#0A0A0B"` |
| **Packaged Assets** | `assets/icon-80.png` (80×80), `assets/icon-130.png` (130×130), `assets/bg-1920x1080.png` (1920×1080) |
| **Store Upload Assets** | `web/platforms/webos/assets/store-icon-400.png` (400×400), `bg-1920x1080.png`, 1920×1080 screenshots |

> **Store Edition Scope:** Official LG Store builds compile out download-queue, torrent/Usenet, and media-request features at build time (`VITE_STORE_EDITION=true`). The Store Edition provides strictly personal media library browsing, search, and playback from the user's own self-hosted Constellarr + Jellyfin servers.

---

## 2. Store Edition Screen Map

```mermaid
flowchart LR
    Launch["Launch Splash (#0A0A0B)"] --> Check{"Saved Session?"}
    Check -- "No / Signed Out" --> Connect["Connect & Pairing Screen"]
    Connect -- "Pair / Sign In" --> Home["Home Screen (Nav Rail)"]
    Check -- "Yes" --> Home

    Home --> Library["Library Screen (Movies / TV)"]
    Home --> Search["Search Screen"]
    Home --> Account["Account & Playback Settings"]
    Home --> Detail["Movie / Series Detail Screen"]

    Library --> Detail
    Search --> Detail
    Detail -- "Play / Resume" --> Player["Full-Screen Video Player"]
    Home -- "Continue Watching / Next Up" --> Player

    Player -- "Back (461)" --> Detail
    Account -- "Sign Out (Confirm)" --> Connect
    Home -- "Back (461) -> Confirm Exit" --> Exit["webOS.platformBack()"]
```

---

## 3. Screen-by-Screen User Flows

### 3.1 Launch & Connect / Pairing Screen
- **Entry:** App starts on a `#0A0A0B` splash screen and checks app-isolated local storage for an existing server connection (`constellarr.tv.connection.v1`). If no session exists (or the saved token was revoked), the Connect screen opens.
- **Inputs & Flows:**
  1. **Server Address:** User enters their self-hosted Constellarr server URL (e.g., `https://demo.example.com`) using the webOS virtual keyboard.
     - Plain `http://` addresses on non-private/internet hosts display an explicit confirmation dialog warning before sending credentials.
     - Redirects (`3xx`) are refused (`redirect: "manual"`) with a clear actionable error message.
  2. **Authentication Methods:**
     - **Pairing Code (recommended for TV):** User enters a short-lived pairing code generated in their Constellarr web UI (`POST /api/v1/auth/devices/pair`).
     - **Username & Password:** Supports local Constellarr or Jellyfin sign-in (`POST /api/v1/auth/devices`) depending on `GET /api/v1/auth/status`.
     - **Device Token:** Paste an existing device token directly.
- **Success:** Mints/verifies a device token, persists the connection in local storage, opens the SSE event stream (`GET /api/v1/events`), and transitions to **Home**.

### 3.2 Home Screen
- **Layout:** Collapsible left navigation rail (`Home`, `Movies`, `TV Shows`, `Search`, `Account`) + scrollable main content area.
- **Content:**
  - **Spotlight Hero Banner:** Features the top resumable or recent title with backdrop artwork, metadata, and primary **Play / Resume** and secondary **Details** actions.
  - **Continue Watching Rail:** Horizontal rail of in-progress movies and episodes with progress bars; selecting opens playback or details.
  - **Next Up Rail:** Next unwatched episode in active TV series.
  - **Recently Added Rails:** Recently added Movies and TV Shows from the user's library.
- **Live Updates:** Automatically refreshes on server SSE events with graceful polling fallback when SSE is unavailable.
- **Empty / Offline States:** Renders explicit loading, empty-library, and server-unreachable states (with a **Try again** button) — never placeholder or invented content.

### 3.3 Library Screen (Movies & TV Shows)
- **Navigation:** Accessed from the left navigation rail (`Movies` or `TV Shows`).
- **Controls:** Filter/sort chips across the top (e.g., sort by Title, Recently Added, Year, Rating) above a 6-column 10-foot poster grid.
- **Selection:** Pressing **OK / Enter** or clicking a poster card opens **Movie Detail** or **Series Detail**.

### 3.4 Detail Screen (Movie & Series)
- **Movie Detail:** Shows poster, title, year, runtime, rating, availability status, overview, and **Play / Resume** primary button.
- **Series Detail:** Shows poster, title, year, overview, **Next Up / Play** primary button, **Season** selector chips, and an episode list displaying episode thumbnail, code (`S01E01`), title, runtime, and watched/progress indicator.
- **Back Key (`461`):** Returns cleanly to the previous screen (Home, Library, or Search).

### 3.5 Search Screen
- **Input:** Focusable search text field opening the webOS on-screen keyboard.
- **Keyboard Escape Rule:** While typing, `Left`/`Right` move the text cursor; pressing `Up`/`Down` exits the input field so the remote never gets trapped inside the text box.
- **Results:** Displays matching Movies and TV Series from the user's Constellarr library with explicit empty-query and no-results states.

### 3.6 Full-Screen Video Player
- **Playback Pipeline:**
  1. Requests a Jellyfin playback session and item mapping from Constellarr, then negotiates playback via `POST /Items/{id}/PlaybackInfo` with an LG webOS `DeviceProfile`.
  2. **Direct Play** (HTML5 `<video>`): Streams the original file directly when the TV hardware supports the container/codecs (H.264 8-bit, HEVC, VP9, AV1 where detected, AC-3, E-AC-3, AAC, MP3, FLAC, Opus).
  3. **Client-Side Subtitles:** Renders WebVTT/SRT natively and styled/bitmap subtitles client-side without forcing server burn-in.
  4. **Direct Stream / Remux:** Automatically remuxes Dolby Vision MKV → fMP4 or transcodes unsupported audio (e.g. TrueHD/DTS) while copying original video bit-for-bit.
  5. **Explicit Video Transcode:** Prompts the user via a confirmation dialog before triggering full server video transcoding when the TV silicon cannot decode the video codec (e.g., 10-bit H.264 Hi10P or DVD/Blu-ray folders).
- **Controls & HUD:**
  - Displays title/episode header, playback method badge, seek timeline with tabular timecodes, Play/Pause, Seek Back/Forward, Audio/Subtitle track drawer, and Quality selector.
  - Auto-hides after inactivity during playback; any D-pad press, media key, or Magic Remote pointer movement reveals the HUD.
  - Reports `Start`, periodic `Progress`, and `Stopped` events back to Jellyfin so resume position stays synchronized across devices.
- **Screensaver:** HTML5 `<video>` playback automatically suppresses the webOS screensaver while playing and restores normal behavior when paused or exited.

### 3.7 Account & Settings Screen
- **Account Summary:** Displays signed-in user avatar/name, role summary, and connected server address.
- **Playback Preferences:** Focusable toggles persisted locally:
  - Direct Stream / Remux (`allowDirectStreamRemux`)
  - Client-side subtitle rendering (`allowClientWasmSubtitles`)
  - Auto-allow server video transcode (`autoVideoTranscode`)
- **Sign Out:** Selecting **Sign out** opens a confirmation dialog (`TvConfirmDialog`). Confirming revokes the minted device token (`DELETE /api/v1/auth/devices/current`), clears local storage, and returns to the **Connect** screen.

---

## 4. Remote Control & Input Behavior

### 4.1 5-Way D-Pad Navigation
- Deterministic LRUD spatial focus engine (`TvFocusProvider`) evaluates all visible `[data-focusable="true"]` controls in the active scope.
- **Visual Focus Indicator:** Every focused control displays a high-contrast `#FFFFFF` border (`2px`–`3px`), primary surface inversion or raised fill, and subtle `1.02x`–`1.04x` scale so focus is unmistakable from 10 feet.
- **Modal Focus Traps:** All confirmation dialogs and track/action drawers mark `data-focus-trap="true"`, automatically move focus into the dialog on open, prevent D-pad escape behind the modal, and restore prior focus on close.

### 4.2 LG Magic Remote Pointer (`cursorStateChange`)
- `createWebOsPlatform()` subscribes to `document`'s native `cursorStateChange` event and reads `event.detail.visibility`.
- **Pointer Visible (`true`):** Hovering any button, rail item, poster card, chip, or list row synchronizes DOM focus to the hovered element (`usePointerFocusHandlers`), so clicking/OK acts immediately on the hovered target with clear visual focus feedback.
- **Pointer Hidden (`false`) / D-Pad Press:** Pressing any directional key immediately clears pointer mode (`cursorVisible = false`) and resumes pure 5-way D-pad spatial navigation from the currently focused element with zero focus loss.

### 4.3 Back Key (`keyCode 461`) & App Exit Flow
- `appinfo.json` sets `"disableBackHistoryAPI": true` so the browser history stack never intercepts the physical Back key.
- `createWebOsPlatform().mapKeyEvent()` maps `event.keyCode === 461` to `"Back"`.
- **Back Priority Order (LIFO handler stack):**
  1. Close any open confirmation dialog (`TvConfirmDialog`) or player drawer.
  2. Exit the full-screen video player (stops playback, reports `Stopped` to Jellyfin, returns to previous screen).
  3. Navigate back from Detail screens to the parent screen (Home, Library, or Search).
  4. On top-level screens (Home, Library, Search, Account, Connect), pressing Back opens the **Exit Constellarr TV?** confirmation dialog (`Cancel` focused by default, `Exit` secondary/primary choice).
  5. Confirming **Exit** invokes `window.webOS.platformBack()` (with fallback to `window.PalmSystem.platformBack()`).

### 4.4 Media & Color Remote Keys
| Physical Remote Key | Key / KeyCode | Behavior |
| --- | --- | --- |
| **D-Pad Up / Down / Left / Right** | `Arrow*` / `38, 40, 37, 39` | Spatial focus navigation; inside Player HUD, seeks or moves focus |
| **OK / Select** | `Enter` / `13` | Activates focused control; toggles Play/Pause or shows HUD in Player |
| **Back** | `461` (`Escape` on Simulator) | Closes overlay → exits Player → pops route → opens Exit confirmation |
| **Play** | `MediaPlay` / `415` | Starts/resumes video playback |
| **Pause** | `MediaPause` / `19` | Pauses video playback |
| **Play/Pause** | `MediaPlayPause` | Toggles playback state |
| **Stop** | `MediaStop` / `413` | Stops playback, reports Stopped to Jellyfin, returns to previous screen |
| **Rewind** | `MediaRewind` / `412` | Seeks backward during playback |
| **Fast Forward** | `MediaFastForward` / `417` | Seeks forward during playback |

### 4.5 App Lifecycle & Relaunch
- Listens to `visibilitychange` and `webOSRelaunch`:
  - When backgrounded (`hidden`), pauses active playback (reporting `Stopped` / `Progress` to Jellyfin) and closes the live SSE stream to conserve TV memory and network resources.
  - When foregrounded or relaunched (`webOSRelaunch`), reconnects SSE and re-verifies session health cleanly.

---

## 5. QA Test Server Setup Instructions (for LG QA Reviewers)

Because Constellarr TV is a Bring-Your-Own-Media client, LG QA requires a live, HTTPS-reachable demonstration server with legal test media during review.

### 5.1 Preparing the Demo Environment
1. Deploy a dedicated test instance of **Constellarr** + **Jellyfin** behind valid **HTTPS** (e.g., `https://demo.example.com`) with no redirect loops or captive login proxies on `/api/v1/*`.
2. Configure CORS headers on the Constellarr `/api/v1/*` routes so packaged `file://` webOS apps (`Origin: null` / `file://`) are accepted:
   - `Access-Control-Allow-Origin: *` (or echo `Origin: null` / `file://`)
   - `Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS`
   - `Access-Control-Allow-Headers: Authorization, Content-Type, Accept`
   - `Access-Control-Expose-Headers: X-Indexer-Failures`
3. Populate the Jellyfin demo library **exclusively with public-domain / Creative Commons titles** (for example: *Big Buck Bunny*, *Sintel*, *Tears of Steel*, *Elephants Dream*) across both Movies and a short multi-episode TV Series, including external WebVTT/SRT subtitles.
4. Create a dedicated read-only QA user account (`library.read` permission only) linked to a matching Jellyfin user, and confirm playback works over HTTPS without requiring transcoding on webOS.

### 5.2 QA Credentials Template (Paste into Seller Lounge "Test Info")
*(Do not commit real server URLs or credentials to this repository. Fill in these placeholders directly inside the LG Seller Lounge submission portal.)*

```text
App Flavor: Store Edition (BYO-Media Client)
Demo Server URL: https://demo.example.com
Sign-in Method: Local (or Jellyfin)
QA Username: <QA_USERNAME>
QA Password: <QA_PASSWORD>
(Optional) Pairing Code: Generate a fresh code if testing pairing flow

Verification Steps:
1. Launch Constellarr TV -> Enter Demo Server URL -> Sign in with QA credentials.
2. Browse Home rails (Continue Watching / Recently Added), Movies, TV Shows, and Search using both 5-way D-pad and Magic Remote pointer.
3. Open a Movie (e.g., Big Buck Bunny) -> Select Play -> Test Pause, Play, Rewind, Fast Forward, and Subtitle/Audio drawer.
4. Press Back (461) to exit Player -> Press Back from Home to verify Exit Confirmation dialog -> Confirm Exit.
5. Open Account -> Sign out (verify confirmation dialog and return to Connect screen).
```

---

## 6. Pre-Submission Checklist (LG Seller Lounge)

- [ ] Built with `npm run package:webos:store` (`VITE_STORE_EDITION=true`), producing unsigned `constellarr-tv-<version>-webos-store.ipk`.
- [ ] Verified in LG webOS TV Simulator / physical webOS TV with zero console errors over `file://`.
- [ ] Verified both 5-way D-pad AND Magic Remote pointer (`cursorStateChange`) on every screen.
- [ ] Verified Back key (`461`) exits cleanly via `webOS.platformBack()` after user confirmation on top-level screens.
- [ ] Uploaded `store-icon-400.png` (`400x400`), `bg-1920x1080.png`, 1920×1080 screenshots, and published Privacy Policy URL (`PRIVACY_POLICY.md`).
- [ ] Downloaded and completed the latest LG **Self-Checklist** from LG Seller Lounge and attached this **UX Scenario**.
- [ ] Verified the HTTPS QA demo server is online and stocked with public-domain media for the full review window.
