# Samsung Apps TV Seller Office Submission Checklist — Constellarr TV

Use this checklist when signing, pre-testing, and submitting **Constellarr TV (Store Edition)** to the **Samsung Apps TV Seller Office** (`seller.samsungapps.com/tv`).

---

## 1. Package & `config.xml` Verification

Verify `web/platforms/tizen/config.xml` and the staged build output (`npm run package:tizen:store`):

- [ ] **Application ID:** `Constellrr.ConstellarrTV` (`package="Constellrr"`, `id="https://constellarr.app/tv"`).
- [ ] **Profile & Minimum OS:** `<tizen:profile name="tv-samsung"/>` and `required_version="5.5"` (covers 2020 Tizen 5.5 and 2021+ Tizen 6.0+ TVs).
- [ ] **Store Edition Flag:** Built with `VITE_STORE_EDITION=true` so Downloads, Torrents/Usenet, Explore, and Requests are compiled out (strict Bring-Your-Own-Media client).
- [ ] **Public-Level Privileges ONLY** (no Partner or Platform privileges declared):
  - `http://tizen.org/privilege/internet`
  - `http://tizen.org/privilege/tv.inputdevice`
- [ ] **Manifest Settings:**
  - `screen-orientation="landscape"`
  - `hwkey-event="enable"`
  - `background-support="disable"`
  - `encryption="disable"`
  - `<feature name="http://tizen.org/feature/screen.size.normal.1080.1920"/>`
  - `<icon src="assets/icon-512x423.png"/>`
- [ ] **Runtime Bundle (`file://` safe):**
  - Classic IIFE script (`<script defer src="./assets/app.js">`, no `type="module"` or `crossorigin`).
  - `<script src="$WEBAPIS/webapis/webapis.js"></script>` injected in `<head>` by `web/vite.config.ts`.
  - Version in staged `config.xml` matches release semver (`X.Y.Z`, strictly monotonic on every Seller Office update).

---

## 2. Certificates, Author `.p12` Backup & CI Secrets

Samsung TV Seller Office requires `.wgt` packages signed with a **Samsung Author Certificate** and a **Public-level Distributor Certificate** created via Tizen Studio Certificate Manager (with the **Samsung Certificate Extension** installed).

### 2.1 Permanent Author Certificate Backup (CRITICAL)
- [ ] Generate the Author Certificate (`author.p12`) and Public Distributor Certificate (`distributor.p12`) in Tizen Studio Certificate Manager under a dedicated profile (e.g., `constellarr-store`).
- [ ] **Back up `author.p12` and its password permanently** (encrypted offline backup + password manager).
  > **Warning:** Samsung binds `Constellrr.ConstellarrTV` to your Author Certificate permanently. If you lose `author.p12`, you cannot publish updates to the existing app listing.
- [ ] Keep all `.p12` files, `profiles.xml`, and passwords strictly outside Git (never commit certificate material).

### 2.2 GitHub Actions Release Signing Secrets
`.github/workflows/release.yml` automatically signs `constellarr-tv-<version>-tizen-store.wgt` via Tizen CLI Docker whenever all four repository secrets are configured (and cleanly falls back to `-unsigned.wgt` when they are not yet set):

| GitHub Secret | Contents | How to Generate Locally |
| --- | --- | --- |
| `TIZEN_AUTHOR_P12_BASE64` | Base64-encoded `author.p12` | `base64 -w 0 author.p12` (macOS: `base64 -i author.p12 \| tr -d '\n'`) |
| `TIZEN_DISTRIBUTOR_P12_BASE64` | Base64-encoded `distributor.p12` | `base64 -w 0 distributor.p12` |
| `TIZEN_CERT_PASSWORD` | Certificate `.p12` password | Plain secret value (stored masked in GitHub Actions Secrets) |
| `TIZEN_PROFILES_XML_BASE64` | Base64-encoded `profiles.xml` | `base64 -w 0 profiles.xml` (pointing to `/certs/author.p12` and `/certs/distributor.p12`) |

Example `profiles.xml` structure (replace `<PROFILE_NAME>` and password placeholder with your exported profile metadata; do not commit real values):

```xml
<?xml version="1.0" encoding="UTF-8" standalone="no"?>
<profiles active="constellarr-store" version="3.1">
  <profile name="constellarr-store">
    <profileitem ca="" distributor="0" key="/certs/author.p12" password="<ENCRYPTED_OR_PROFILE_PASSWORD>" rootca=""/>
    <profileitem ca="" distributor="1" key="/certs/distributor.p12" password="<ENCRYPTED_OR_PROFILE_PASSWORD>" rootca=""/>
  </profile>
</profiles>
```

- [ ] Verify signed `.wgt` contains both `author-signature.xml` and `signature1.xml` (`unzip -l constellarr-tv-<version>-tizen-store.wgt`).
- [ ] For **Full Edition** sideloading (`constellarr-tv-<version>-tizen-full-unsigned.wgt`), users re-sign locally with a Distributor Certificate containing their TV's DUID via Tizen Studio or `tizen package -t wgt -s <profile>`.

---

## 3. Seller Account & Distribution (US Public Seller → Global Partner Seller)

- [ ] Register and verify a Samsung Seller account at `https://seller.samsungapps.com/tv`.
- [ ] **Understand Default Public Seller Region:** New **Public Seller** accounts can distribute apps to the **United States** only by default.
- [ ] **Upgrading to Global Distribution (Partner Seller):**
  1. Complete your initial US Public Seller profile and prepare your clean Store Edition build + Privacy Policy URL + QA demo server.
  2. In Samsung TV Seller Office, open **1:1 Q&A / Membership Upgrade** and request **Partner Seller** status to enable worldwide country distribution.
  3. Provide your organization/developer details, app overview (Bring-Your-Own-Media client for self-hosted Constellarr + Jellyfin servers), and target markets.
  4. Once approved as a Partner Seller, select additional release countries/regions in the app's **Service Country** settings before submitting the next version.

---

## 4. Store Listing & Media Assets

- [ ] **App Icon (`512x423`):** `web/platforms/tizen/assets/icon-512x423.png` (`512×423` PNG, `<= 300 KB`).
- [ ] **Foreground / Logo Layer (`1920x1080`):** `web/platforms/tizen/assets/store-foreground-1920x1080.png` (`1920×1080` transparent PNG, `<= 300 KB`).
- [ ] **Screenshots (4 required):** Four `1920×1080` (or `1280×720`) JPG screenshots (`<= 500 KB` each) captured from the Store Edition (Connect, Home, Library/Detail, Video Player playing public-domain media — no copyrighted posters or sideload-only screens).
- [ ] **Privacy Policy URL:** Public HTTPS link to `PRIVACY_POLICY.md` (zero telemetry, self-hosted connections only).
- [ ] **Category & Content Rating:** Video / Media Player, appropriate age rating (self-hosted BYO media).
- [ ] **Supported TV Model Groups:** Select target 2020+ (`Tizen 5.5` / `Tizen 6.0+`) TV model groups tested on Tizen TV Simulator/Emulator and physical Samsung hardware.

---

## 5. Automated Pre-Test & Samsung QA Functional Compliance

Run Samsung Seller Office's **Automated Pre-Test** and verify every manual QA check below on a Samsung Tizen TV or Tizen TV Emulator:

### 5.1 Return Key (`keyCode 10009`) & Exit Confirmation
- [ ] Pressing **Return (`10009`)** closes any open modal/drawer first.
- [ ] Pressing **Return (`10009`)** inside the video player stops playback cleanly, restores the screensaver, reports `Stopped` to Jellyfin, and returns to the previous screen.
- [ ] Pressing **Return (`10009`)** from Detail screens navigates back to the parent view (Home, Library, or Search).
- [ ] Pressing **Return (`10009`)** on top-level screens displays an **Exit Constellarr TV?** confirmation dialog (`TvConfirmDialog`) instead of silently exiting or doing nothing.
- [ ] Confirming Exit invokes `tizen.application.getCurrentApplication().exit()`.

### 5.2 Remote Control & Key Registration
- [ ] `tizen.tvinputdevice.registerKeyBatch` (with `registerKey` fallback) registers:
  - `MediaPlay`, `MediaPause`, `MediaPlayPause` (`10252`), `MediaStop`, `MediaFastForward`, `MediaRewind`
  - `ColorF0Red`, `ColorF1Green`, `ColorF2Yellow`, `ColorF3Blue`
- [ ] Keys are unregistered cleanly on app teardown.
- [ ] All interactive elements are reachable via 5-way D-pad (`ArrowUp/Down/Left/Right` + `Enter`) with a clearly visible focus ring and no focus traps (Up/Down exit `<input>` fields).

### 5.3 AVPlay & Video Playback Behavior
- [ ] Uses Samsung `webapis.avplay` (`<object type="application/avplayer">`) for Direct Play / HLS playback on Tizen hardware.
- [ ] Handles Samsung codec realities via the 4-tier `DeviceProfile`:
  - Direct Plays H.264 (8-bit), HEVC, VP9, AC-3, E-AC-3, AAC, MP3, FLAC, Opus in MKV/MP4.
  - Converts unsupported audio (e.g. DTS / TrueHD) via Direct Stream (`-c:v copy`) without unnecessary video transcoding.
  - Prompts explicitly before server video transcoding for unsupported video formats (e.g., 10-bit H.264 Hi10P, Dolby Vision Profile 5, DVD/Blu-ray folders).
- [ ] Calls `webapis.avplay.stop()` and `webapis.avplay.close()` reliably when exiting playback or when the app moves to background (`visibilitychange` → `hidden`), releasing the hardware decoder cleanly.
- [ ] Reports playback `Start`, `Progress`, and `Stopped` to Jellyfin without leaking `ApiKey` tokens into logs or error messages.

### 5.4 Screensaver Management (`webapis.appcommon`)
- [ ] Calls `webapis.appcommon.setScreenSaver(SCREEN_SAVER_OFF)` when video playback begins or resumes.
- [ ] Calls `webapis.appcommon.setScreenSaver(SCREEN_SAVER_ON)` whenever video playback pauses, stops, errors, exits, or the app is backgrounded (`visibilitychange` → `hidden`).

### 5.5 Network, CORS & Pre-Test Hygiene
- [ ] All Constellarr & Jellyfin requests use `redirect: "manual"` and never send credentials across redirects.
- [ ] Disconnecting TV network displays an explicit error/offline state with a working **Try again** button (no frozen spinner, no uncaught Promise rejections, no blank screen).
- [ ] Packaged `.wgt` passes Samsung Seller Office Pre-Test without missing icons, invalid `config.xml`, forbidden privileges, or broken relative asset paths.

---

## 6. QA Test Notes Template (for Samsung Seller Office)

Fill in the placeholders below directly in Samsung Seller Office's **Test Guide / QA Notes** field (never commit real server URLs or credentials to Git):

```text
App Type: Bring-Your-Own-Media (BYO) client for self-hosted Constellarr + Jellyfin servers.
Flavor: Store Edition (library browsing, search, and playback only).

Test Server URL (HTTPS): https://demo.example.com
Sign-in Method: Local (or Jellyfin)
Test Account Username: <QA_USERNAME>
Test Account Password: <QA_PASSWORD>
(Optional) Pairing Code: <6_DIGIT_PAIRING_CODE>

Server Prerequisites Verified:
- Valid HTTPS certificate (no redirects on /api/v1/*)
- CORS enabled for packaged file:// app origin (Authorization, Content-Type, Accept)
- Library contains only public-domain / Creative Commons test media (e.g., Big Buck Bunny, Sintel)

Recommended QA Test Flow:
1. Launch app -> Enter Test Server URL -> Sign in with Test Account credentials.
2. Navigate Home, Movies, TV Shows, and Search via 5-way D-pad.
3. Open a movie -> Press Enter on Play -> Verify playback via AVPlay, HUD controls, Play/Pause/Rewind/FastForward/Stop media keys, and screensaver suppression during playback.
4. Press Return (10009) to stop playback and return to Detail; verify screensaver re-enables.
5. Press Return (10009) back to Home, then press Return again -> Verify Exit confirmation dialog -> Confirm Exit.
6. Open Account -> Sign out -> Confirm dialog -> Verify return to Connect screen.
```
