# Web TV App (LG webOS & Samsung Tizen)

Alongside the native Android TV app (`app/`), `web/` holds a single React + TypeScript + Vite
packaged web application targeting **LG webOS TV** (`.ipk`) and **Samsung Tizen TV** (`.wgt`).

## Dual Flavors (Store vs. Full)

| Flavor | Build Flag | Scope | Distribution |
| --- | --- | --- | --- |
| **Store** | `VITE_STORE_EDITION=true` | Home, Library, Search, Playback, Account (clean BYO-media client; Downloads/Torrents/Requests compiled out) | Official LG Seller Lounge (`.ipk`) & Samsung Apps TV Seller Office (signed `.wgt`) |
| **Full** | `VITE_STORE_EDITION=false` | Full parity with Android TV (adds Explore & Requests and Downloads) | Direct sideloading via LG Developer Mode / `webos-dev-manager` / Tizen DUID re-signing |

## Compatibility & Packaging Rules

- **Engine baseline:** Primary target is **webOS 6.0+ / Tizen 6.0+ (2021+, Chromium 79+)**, transpiled to **Chromium 68 / ES2017** (`vite.config.ts`) so 2020 models (webOS 5 / Tizen 5.5) also run cleanly.
- **`file://` compatibility:** Production TV bundles emit classic non-module IIFE scripts (`format: "iife"`, no `type="module"` or `crossorigin`) because Chromium blocks ES module imports over `file://`.
- **No-redirect security:** All Constellarr and Jellyfin `fetch()` calls use `redirect: "manual"`, refusing `opaqueredirect` responses so bearer tokens and passwords are never forwarded.
- **Authenticated SSE & artwork:** `GET /api/v1/events` streams via `fetch().body.getReader()`, and `/api/v1/...` artwork loads into a bounded LRU Blob URL cache (`ArtworkBlobCache`) so Bearer headers are sent without placing tokens in URLs.

## Constellarr Server Prerequisite (CORS)

Packaged webOS and Tizen apps load from `file://`. The current main server rejects cross-site browser requests. Sending extra response headers alone cannot make pairing work. Use an existing TV-compatible endpoint or put a dedicated TV origin on the trusted LAN or VPN. Keep the main web origin and its browser protections unchanged.

[Example Caddy configuration](Caddyfile.tv) for the server operator

1. Restrict the listener to the trusted network. Replace the example hostname and fixed upstream address. Use HTTPS with a certificate trusted by the TV. Keep Caddy's admin endpoint private.
2. Use the dedicated address on the TV. The example accepts the packaged origins `null` and `file://`, answers preflights and forwards the listed API methods only. **An opaque origin does not identify a trusted app.** The proxy removes cookies, requires explicit bearer credentials except for server status and device sign-in, and leaves account permission checks to Constellarr. Never install these rules on the main browser origin.
3. Check pairing, Home and live events. The Jellyfin address returned by the server must also be reachable from the TV and allow the relevant playback requests. The example handles Constellarr traffic only. No proxy is required for native Android TV.

## 4-Tier Smart TV Playback Pipeline

1. **Direct Play:** Original file from Jellyfin (`/Videos/{id}/stream?static=true`), using `webapis.avplay` on Samsung Tizen and `<video>` on LG webOS.
2. **Client-Side Subtitles:** SRT/WebVTT rendered in-app, and Blu-ray PGS bitmap subtitles decoded off the main thread via a `file://`-safe Blob Web Worker and composited onto a 1080p-capped `<canvas>` without forcing server burn-in. Styled ASS/SSA and VobSub are not falsely advertised as plain text, letting Jellyfin handle them via its server subtitle pipeline.
3. **Direct Stream / Remux (`-c:v copy`):** Platform `DeviceProfile` lets Jellyfin copy original video bit-for-bit while converting unsupported audio (e.g., TrueHD/DTS → E-AC-3/AC-3/AAC) or remuxing Dolby Vision MKV → fMP4 on LG webOS.
4. **Explicit Video Transcode:** Prompt before server video conversion when TV silicon cannot decode the video codec (e.g. 10-bit H.264 Hi10P, Dolby Vision Profile 5 on Samsung, missing hardware AV1, or DVD/Blu-ray folders).

## Local Commands

```sh
cd web
npm ci
npm run dev                  # Desktop browser dev server
npm run check                # typecheck + lint + unit tests + all 4 platform/flavor builds
npm run package:webos:store  # Produces unsigned .ipk for LG Seller Lounge & webOS sideloading
npm run package:tizen:store  # Produces .wgt (signed when Tizen CLI + TIZEN_CERT_PROFILE are set)
```

## Official Store Submission Notes

### LG Seller Lounge (`seller.lgappstv.com`)
- Upload the **unsigned** `constellarr-tv-<ver>-webos-store.ipk` (LG signs during ingestion).
- Required store assets: `web/platforms/webos/assets/store-icon-400.png` (`400x400`), `bg-1920x1080.png`, TV/Simulator screenshots, Privacy Policy URL.
- Required QA documents: freshly downloaded **Self-Checklist** + **UX Scenario** covering D-pad, Magic Remote pointer (`cursorStateChange`), Back key (`461` / `webOS.platformBack()`), and working demo server credentials stocked with public-domain media.

### Samsung Apps TV Seller Office (`seller.samsungapps.com/tv`)
- Requires a **signed** `.wgt` using your backed-up Samsung **Author Certificate** (`.p12`) and **Distributor Certificate** (Public privilege level; keep the Author `.p12` backed up permanently for future updates).
- New Public Seller accounts distribute to the **United States** by default; request **Partner Seller** status through Seller Office for global distribution.
- Required store assets: `web/platforms/tizen/assets/store-foreground-1920x1080.png` (`1920x1080`, `<=300 KB`), `icon-512x423.png` (`512x423`, `<=300 KB`), 4 screenshots (`1920x1080` or `1280x720` JPG, `<=500 KB`), and working demo server credentials.
