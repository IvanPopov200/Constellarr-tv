# Architecture

How the modules in Constellarr TV fit together. `AGENTS.md` holds the project rules.

## Package Map

| Package | Responsibility |
| --- | --- |
| `core/theme` | Dark-only design tokens (`ConstellarrColors`, `ConstellarrType`, `ConstellarrSpace`, `ConstellarrRadius`) mirrored from `Constellarr/docs/DESIGN.md`. |
| `core/api` | OkHttp JSON clients per server area (`AuthApi`, `HomeApi`, `MoviesApi`, `TvApi`, `DiscoveryApi`, `RequestsApi`, `DownloadsApi`, `PlaybackApi`, `EventsApi`) and URL/cleartext validation (`UrlSafety`). |
| `core/session` | Android Keystore credential storage (`EncryptedCredentialStore`) and `SessionManager` (auth checks, permission gates, foreground SSE stream). |
| `core/ui` | 10-foot Compose for TV primitives (`TvHeroBanner`, `TvMediaRail`, `TvPosterCard`, `TvWatchCard`, `TvConfirmDialog`, `TvStatusPill`, `TvProgressBar`), formatters, artwork URL resolution, and shared status vocabulary. |
| `player` | `PlaybackEngine` seam, `VlcEngine` and `VlcFontCache` (the only files importing `org.videolan.libvlc.*`), the device video check (`VideoSupport`), and serialized `PlaybackReporter`. |
| `feature/*` | Self-contained product areas: `onboarding`, `home`, `library`, `search`, `explore`, `downloads`, `player`. |
| `navigation` | Type-safe Compose Navigation routes (`TvRoutes.kt`) and collapsible left `TvNavigationRail` shell (`TvAppShell.kt`). |

## Live Updates & Polling Fallback

`SessionManager` holds one `GET /api/v1/events` SSE stream open while signed in and in the foreground (`onForeground` / `onBackground` from `MainActivity`).

- `ServerEvent.TopicChanged` and `ServerEvent.Resync` trigger targeted reloads in active screens.
- `ServerEvent.Progress` patches live download rows in place (Home and Downloads) without triggering full refetches or layout jumps.
- `ServerEvent.AccountChanged` and `ServerEvent.SignedOut` trigger a serialized `/auth/me` recheck; a revoked token signs the TV out cleanly.
- If the SSE stream closes or goes quiet for 50 seconds, `sseConnected` flips to `false` and live screens fall back to bounded polling while the stream reconnects with exponential backoff.

## Security Model

- Credentials (`SavedConnection`) are stored exclusively in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM` `MasterKey`).
- `ApiClient` and `PlaybackApi` disable automatic HTTP redirects (`followRedirects(false)`, `followSslRedirects(false)`), preventing bearer tokens, passwords, or Jellyfin credentials from forwarding to an unintended host.
- Before sending a pairing code, password, API token, or Jellyfin session over plain `http://` to a non-private host (anything outside RFC1918, loopback, CGNAT/Tailscale `100.64.0.0/10`, `*.ts.net`, `*.local`, or single-label LAN hostnames), the app prompts with a confirmation dialog (`sendsInTheClear`).
- Only `minted` device tokens (created via pairing or sign-in) are revoked via `DELETE /api/v1/auth/devices/current` on sign-out; pasted API tokens are forgotten locally.
- Navigation routes carry Constellarr IDs only (`PlayerMovieRoute(movieId)`, `PlayerEpisodeRoute(seriesId, episodeId)`). Stream URLs and Jellyfin tokens never enter routes, logs, or user-facing error strings.
