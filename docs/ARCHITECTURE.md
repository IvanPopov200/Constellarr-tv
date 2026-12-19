# Architecture

How the modules in Constellarr TV fit together. `AGENTS.md` holds the project rules.

## Package Map

| Package | Responsibility |
| --- | --- |
| `core/theme` | Dark-only design tokens (`ConstellarrColors`, `ConstellarrType`, `ConstellarrSpace`, `ConstellarrRadius`) mirrored from `Constellarr/docs/DESIGN.md`. |
| `core/api` | OkHttp JSON clients per server area (`AuthApi`, `HomeApi`, `MoviesApi`, `TvApi`, `DiscoveryApi`, `RequestsApi`, `DownloadsApi`, `PlaybackApi`, `JellyfinBrowseApi`, `EventsApi`) and URL/cleartext validation (`UrlSafety`). |
| `core/session` | Android Keystore credential storage (`EncryptedCredentialStore`), `SessionManager` (auth checks, permission gates, foreground SSE stream), the shared `SessionDataStore` caches, and `TitleArtCache` (backdrops, logos and cast per title). |
| `core/ui` | The Marquee design system for 10-foot Compose for TV (`Marquee.kt`: card frame with an outside focus ring, poster and 16:9 cards, ambient `MarqueeBackdrop`, hero copy, tabs, pills, buttons; `MarqueeSheets.kt`: side sheets for actions, options and confirmations, toasts; `OnScreenKeyboard`), older primitives (`TvStatusPill`, `TvCallout`, empty and error states), formatters, artwork URL resolution, and shared status vocabulary. |
| `player` | `PlaybackEngine` seam, `VlcEngine` and `VlcFontCache` (the only files importing `org.videolan.libvlc.*`), the device video check (`VideoSupport`), and serialized `PlaybackReporter`. |
| `feature/*` | Self-contained product areas: `onboarding`, `home`, `library`, `search`, `explore`, `downloads`, `player`, and `common` (hero subjects, title pages, spec chips shared by Home, Discover and title pages). |
| `navigation` | Type-safe Compose Navigation routes (`TvRoutes.kt`) and the shell with the top tab bar (`TvAppShell.kt`). |

## Marquee Interaction Model

- A top tab bar (Home, Movies, Shows, Discover, Downloads, Search, account) floats over full-bleed screens. Up from content always lands on the selected tab; selected tabs are underlined and the focused tab is a white pill, so the two never look alike.
- Moving Left or Right in the tab bar opens each tab as focus rests on it (no OK needed), while focus stays in the bar. Down enters the screen: where the viewer last was in it, or at the place the screen registers with `ShellContentEntry`. The screen under a full-bleed layout starts behind the bar, so the platform's focus search never finds it below; the bar handles Down itself. Screens wait with `awaitContentTurn()` before taking focus on their own, so a tab opened from the bar never pulls focus out of it. Back in the bar moves to Home, and from Home leaves the app.
- Home and Discover show an ambient backdrop and hero for the focused title. Text follows focus at once; the backdrop and logo wait about 280 ms for focus to settle. Rows pin at a fixed height (`ProvideTvRowPivotBringIntoViewSpec`).
- Focus never changes layout: cards scale in place and draw their ring outside their bounds. Every screen sets initial focus, and Back returns to the card that was opened. On a series page, Back from the player returns to the episode last played when it was started from the episode row (after Up Next, the later episode, in its season); the shell passes that episode back through the page's `SavedStateHandle`.
- Menu or a long press on OK opens an action sheet. The sheet ignores OK until a press starts inside it: on Android 12 the held key's repeats and release reach the newly opened sheet and would otherwise press its first option. Admin actions (Choose release, gated on `library.write`) sit apart under a divider. Requests, approvals, downloads and sign-out are confirmed in a side sheet before anything is sent; destructive confirmations start on Cancel.
- Watched marks, resume points and episode stills come from Jellyfin through `JellyfinBrowseApi`. They are optional: without them, screens fall back to Constellarr data. Jellyfin images load from public URLs without a token, and Jellyfin is never contacted when its address would send the token in the clear.
- Player routes carry a start position: a number of seconds, `PlayStart.RESUME` (Continue watching and Resume buttons, no second prompt), or `PlayStart.ASK`.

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
- Navigation routes carry Constellarr IDs and a start position only (`PlayerMovieRoute(movieId, startSeconds)`, `PlayerEpisodeRoute(seriesId, episodeId, startSeconds)`). Stream URLs and Jellyfin tokens never enter routes, logs, or user-facing error strings.
