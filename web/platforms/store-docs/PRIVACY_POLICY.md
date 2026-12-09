# Constellarr TV Privacy Policy

**Effective Date:** 2026-01-01  
**Applies To:** Constellarr TV for LG webOS TV (`app.constellarr.tv`), Samsung Tizen TV (`Constellrr.ConstellarrTV`), and Android TV / Google TV (`app.constellarr.tv`).

## 1. Overview

Constellarr TV is a free, open-source television client designed exclusively to connect to **your own self-hosted Constellarr and Jellyfin servers** (Bring Your Own Media).

Constellarr TV does **not** host, supply, or stream any media content of its own, and the Constellarr TV developers do **not** operate any central backend servers, user accounts, or analytics endpoints that receive your data.

## 2. Information We Do Not Collect

Constellarr TV does **not** collect, sell, share, or transmit any personal data to the application developers or to third parties. Specifically:

- **Zero analytics or telemetry:** No usage analytics, viewing history telemetry, or behavioral tracking SDKs are included.
- **Zero advertising:** No ad networks, advertising identifiers, or cross-app tracking identifiers are used.
- **Zero third-party crash reporting:** Crash logs and diagnostics are never uploaded off-device by the app.
- **Zero personal profiling:** The app does not read contacts, location, microphone, camera, or TV viewing history outside your own self-hosted server.

## 3. Connections to User-Configured Servers

When you configure Constellarr TV, all network traffic goes directly from your television to the self-hosted server addresses you choose:

- **Constellarr Server:** Used to authenticate your device, browse your media library, check permissions, load artwork, and receive live server status updates (`GET /api/v1/events`).
- **Jellyfin Server:** Used to retrieve playback stream details, play media from your personal library, load subtitles, and report playback start/progress/stop positions back to your Jellyfin user profile.

All data stored on or processed by your Constellarr and Jellyfin servers is governed solely by the operator of those self-hosted servers (typically you or your household administrator).

## 4. Credentials, On-Device Storage & Transport Security

Constellarr TV stores only the minimum connection information required to keep your TV signed in to your server:

- **Stored locally on the TV:**
  - Your configured Constellarr server URL
  - A revocable device access token minted for this television
  - Local playback preferences (such as remux/direct-stream and subtitle rendering toggles)
- **Passwords are never stored:** When signing in with a local username/password, Jellyfin password, or short-lived pairing code, those credentials are sent directly to your Constellarr server to mint a device token and are never saved on the television.
- **Platform isolation:**
  - **Android TV / Google TV:** Credentials are encrypted via Android Keystore (`EncryptedSharedPreferences`).
  - **LG webOS & Samsung Tizen:** Credentials and preferences are stored strictly within the TV application's platform-isolated local storage sandbox (`constellarr.tv.connection.v1` and `constellarr.tv.preferences.v1`).
- **Transport protections:**
  - Authenticated requests carrying tokens or passwords never follow HTTP redirects (`redirect: "manual"`), preventing accidental credential forwarding.
  - Plain unencrypted `http://` connections to non-private/internet hosts require explicit user confirmation before credentials are transmitted.
  - Playback stream URLs containing Jellyfin access tokens are never written to error dialogs, navigation state, or console logs.

## 5. Data Retention, Deletion & Token Revocation

You have full control over all data stored on your television:

- **Sign out on the TV:** Choosing **Sign out** in the Account screen clears the saved connection from local device storage and sends `DELETE /api/v1/auth/devices/current` to revoke the minted device token on your Constellarr server.
- **Remote revocation:** You can revoke any TV's access token at any time from your Constellarr web interface under **Settings → Connect a phone** (or device sessions).
- **Uninstall or clear app data:** Uninstalling Constellarr TV or clearing app data in your TV's system settings permanently deletes all locally stored connection data and playback preferences.

## 6. Store Edition Scope

Official store distributions published on the LG Content Store / LG Apps and Samsung Apps TV Store are built in **Store Edition** (`VITE_STORE_EDITION=true`), which compiles out non-playback management features so the store app functions strictly as a personal Bring-Your-Own-Media library and playback client.

## 7. Children's Privacy

Constellarr TV does not knowingly collect personal information from anyone, including children under 13 (or the applicable age of digital consent in your jurisdiction). Access to libraries, ratings filters, and user permissions is managed entirely by the owner of the user's self-hosted Constellarr and Jellyfin servers.

## 8. Changes to This Privacy Policy

If this Privacy Policy is updated, the revised version will be published in the Constellarr TV repository with an updated effective date.

## 9. Contact

For privacy questions or security reports regarding Constellarr TV, please open an issue or contact the maintainers via the public project repository:

- **Project Repository:** https://github.com/IvanPopov200/Constellarr-tv
