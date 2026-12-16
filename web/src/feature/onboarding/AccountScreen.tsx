import { ExternalButton } from "../../ui/TrailerButton";
import { useEffect, useMemo, useRef, useState, type JSX } from "react";
import type { StatusModel } from "../../api/formatters";
import { FLAVOR } from "../../config/flavor";
import type { PlatformAdapter } from "../../platform/types";
import {
  signOutNotice,
  type SessionManager,
  type SessionState,
  type SignOutNotice,
} from "../../session";
import { usePointerFocusHandlers } from "../../ui/focus";
import type { TvPreferences } from "../../ui/preferences";
import { TvAvatar, TvButton, TvConfirmDialog, TvStatusPill } from "../../ui/TvPrimitives";

function formatRoleLabel(role: string): string {
  const cleaned = role.trim().replace(/[_-]+/g, " ");
  if (cleaned.length === 0) return "";
  return cleaned
    .split(/\s+/)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1).toLowerCase())
    .join(" ");
}

function liveStreamStatus(sseConnected: boolean): StatusModel {
  return sseConnected
    ? { label: "Connected", tone: "success", live: true }
    : { label: "Polling fallback", tone: "signal", live: false };
}

function AccountDetailRow({ label, value }: { label: string; value: string }) {
  return (
    <div
      style={{
        display: "flex",
        alignItems: "center",
        justifyContent: "space-between",
        padding: "14px 0",
        borderTop: "1px solid var(--color-border)",
      }}
    >
      <span
        style={{
          fontSize: 23,
          color: "var(--color-muted-foreground)",
          marginRight: 28,
        }}
      >
        {label}
      </span>
      <span
        className="tabular-nums"
        style={{
          fontSize: 23,
          fontWeight: 500,
          color: "var(--color-foreground)",
          textAlign: "right",
          overflow: "hidden",
          textOverflow: "ellipsis",
          whiteSpace: "nowrap",
        }}
      >
        {value}
      </span>
    </div>
  );
}

function TvToggleRow({
  title,
  description,
  checked,
  defaultFocus = false,
  onToggle,
}: {
  title: string;
  description: string;
  checked: boolean;
  defaultFocus?: boolean;
  onToggle: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      className="tv-row-item"
      onClick={onToggle}
      {...pointer}
    >
      <div style={{ flex: 1, minWidth: 0, marginRight: 32 }}>
        <div style={{ fontSize: 26, fontWeight: 600, color: "var(--color-foreground)" }}>
          {title}
        </div>
        <div
          style={{
            marginTop: 6,
            fontSize: 22,
            lineHeight: 1.4,
            color: "var(--color-muted-foreground)",
          }}
        >
          {description}
        </div>
      </div>
      <div style={{ display: "flex", alignItems: "center", flexShrink: 0 }}>
        <span
          style={{
            fontSize: 22,
            fontWeight: 600,
            color: checked ? "var(--color-success)" : "var(--color-muted-foreground)",
            marginRight: 16,
          }}
        >
          {checked ? "On" : "Off"}
        </span>
        <div
          aria-hidden="true"
          style={{
            width: 72,
            height: 40,
            borderRadius: "var(--radius-full)",
            background: checked ? "var(--color-success)" : "var(--color-accent)",
            padding: 5,
            display: "flex",
            alignItems: "center",
            justifyContent: checked ? "flex-end" : "flex-start",
          }}
        >
          <div
            style={{
              width: 30,
              height: 30,
              borderRadius: "var(--radius-full)",
              background: "var(--color-foreground)",
            }}
          />
        </div>
      </div>
    </button>
  );
}

export function AccountScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  sseConnected: boolean;
  preferences: TvPreferences;
  onPreferencesChange: (next: TvPreferences) => void;
  platform: PlatformAdapter;
}): JSX.Element {
  const { signedIn, session, sseConnected, preferences, onPreferencesChange, platform } = props;

  const [showSignOutDialog, setShowSignOutDialog] = useState(false);
  const [signingOut, setSigningOut] = useState(false);
  const [activeNotice, setActiveNotice] = useState<SignOutNotice | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const user = signedIn.user;
  const accountName =
    user?.name && user.name.trim().length > 0
      ? user.name
      : signedIn.unreachable
        ? "Unavailable offline"
        : "Loading account…";

  const formattedRoles = useMemo(
    () => (user?.roles ?? []).map(formatRoleLabel).filter((r) => r.length > 0),
    [user],
  );

  const confirmSignOut = async () => {
    if (signingOut) return;
    setSigningOut(true);
    const res = await session.signOut();
    if (!mountedRef.current) return;
    setActiveNotice(signOutNotice(res));
    setSigningOut(false);
    setShowSignOutDialog(false);
  };

  const confirmMessage = signedIn.connection.minted
    ? "This TV will forget its saved connection and revoke its device token on the server."
    : "This TV will forget its saved connection. Your pasted API token will remain active on the server.";

  const platformLabel = `${platform.defaultDeviceName()} · ${platform.platform}`;
  const editionLabel = `${FLAVOR.storeEdition ? "Store" : "Full"} · v${FLAVOR.appVersion}`;

  return (
    <div style={{ maxWidth: 1120 }}>
      <header className="tv-page-header" style={{ display: "block" }}>
        <h1 className="tv-page-title">Account</h1>
        <p className="tv-page-subtitle">
          Signed-in connection, live updates, and TV playback settings.
        </p>
      </header>

      {activeNotice ? (
        <div
          role="status"
          className="tv-panel"
          style={{ borderColor: "rgba(255, 159, 10, 0.45)", padding: "24px 32px" }}
        >
          <div style={{ fontSize: 25, fontWeight: 700, color: "var(--color-signal)" }}>
            {activeNotice.title}
          </div>
          <div
            style={{
              marginTop: 8,
              fontSize: 22,
              lineHeight: 1.45,
              color: "var(--color-muted-foreground)",
            }}
          >
            {activeNotice.message}
          </div>
        </div>
      ) : null}

      {signedIn.unreachable ? (
        <div
          role="alert"
          className="tv-panel"
          style={{
            borderColor: "rgba(255, 159, 10, 0.45)",
            padding: "24px 32px",
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
          }}
        >
          <div style={{ flex: 1, minWidth: 0, marginRight: 28 }}>
            <div style={{ fontSize: 25, fontWeight: 700, color: "var(--color-signal)" }}>
              Server unreachable
            </div>
            <div
              style={{
                marginTop: 6,
                fontSize: 22,
                color: "var(--color-muted-foreground)",
              }}
            >
              Constellarr could not be reached at {signedIn.connection.serverUrl}.
            </div>
          </div>
          <TvButton
            label="Retry"
            variant="primary"
            defaultFocus
            onClick={() => session.recheckAuth()}
          />
        </div>
      ) : null}

      <section className="tv-panel">
        <div style={{ display: "flex", alignItems: "center", marginBottom: 24 }}>
          <TvAvatar name={accountName} size={76} />
          <div style={{ marginLeft: 24, minWidth: 0, flex: 1 }}>
            <div
              style={{
                fontSize: 34,
                fontWeight: 700,
                overflow: "hidden",
                textOverflow: "ellipsis",
                whiteSpace: "nowrap",
              }}
            >
              {accountName}
            </div>
            {formattedRoles.length > 0 ? (
              <div style={{ display: "flex", flexWrap: "wrap", marginTop: 10 }}>
                {formattedRoles.map((role) => (
                  <span
                    key={role}
                    className="tv-pill"
                    style={{
                      color: "var(--color-foreground)",
                      marginRight: 10,
                      marginBottom: 6,
                    }}
                  >
                    {role}
                  </span>
                ))}
              </div>
            ) : user !== null ? (
              <div style={{ marginTop: 8, fontSize: 21, color: "var(--color-muted-foreground)" }}>
                No roles assigned
              </div>
            ) : null}
          </div>
        </div>

        <AccountDetailRow label="Server" value={signedIn.connection.serverUrl} />

        <div
          style={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            padding: "14px 0",
            borderTop: "1px solid var(--color-border)",
          }}
        >
          <span style={{ fontSize: 23, color: "var(--color-muted-foreground)" }}>
            Live updates
          </span>
          <TvStatusPill status={liveStreamStatus(sseConnected)} />
        </div>

        <AccountDetailRow
          label="Access"
          value={signedIn.connection.minted ? "Paired device token" : "Pasted API token"}
        />
        <AccountDetailRow label="Platform" value={platformLabel} />
        <AccountDetailRow label="Edition" value={editionLabel} />
        <AccountDetailRow label="Jellyfin" value={!signedIn.user ? "Checking…" : signedIn.user.jellyfinRemoved
          ? "Account removed" : signedIn.user.jellyfinId ? "Linked" : "Not linked"} />
        <div className="tv-chip-row">
          {["Support", "Privacy", "Terms"].map(label =>
            <ExternalButton key={label} label={label} url={`https://constellarr.stream/${label.toLowerCase()}/`} />
          )}
        </div>
      </section>

      <section style={{ marginBottom: 32 }}>
        <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
          Playback
        </h2>
        <TvToggleRow
          title="Direct Stream remux"
          description="Keep the original video bit-for-bit while converting incompatible audio or remuxing containers for this TV."
          checked={preferences.allowDirectStreamRemux}
          defaultFocus={!signedIn.unreachable}
          onToggle={() =>
            onPreferencesChange({
              ...preferences,
              allowDirectStreamRemux: !preferences.allowDirectStreamRemux,
            })
          }
        />
        <TvToggleRow
          title="Client-side PGS subtitles"
          description="Decode Blu-ray PGS bitmap subtitles in a background worker canvas instead of asking Jellyfin to burn them into video."
          checked={preferences.allowClientPgsSubtitles}
          onToggle={() =>
            onPreferencesChange({
              ...preferences,
              allowClientPgsSubtitles: !preferences.allowClientPgsSubtitles,
            })
          }
        />
        <TvToggleRow
          title="Automatic video transcoding"
          description="Allow Jellyfin to transcode video automatically when this TV cannot decode a codec. When off, the player asks first."
          checked={preferences.autoVideoTranscode}
          onToggle={() =>
            onPreferencesChange({
              ...preferences,
              autoVideoTranscode: !preferences.autoVideoTranscode,
            })
          }
        />
      </section>

      <div style={{ display: "flex", alignItems: "center", paddingBottom: 32 }}>
        <TvButton
          label="Recheck connection"
          variant="secondary"
          onClick={() => session.recheckAuth()}
        />
        <div style={{ marginLeft: 20 }}>
          <TvButton
            label={signingOut ? "Signing out…" : "Sign out"}
            variant="destructive"
            disabled={signingOut}
            onClick={() => setShowSignOutDialog(true)}
          />
        </div>
      </div>

      <TvConfirmDialog
        open={showSignOutDialog}
        title="Sign out of Constellarr?"
        message={confirmMessage}
        confirmLabel={signingOut ? "Signing out…" : "Sign out"}
        cancelLabel="Cancel"
        destructive
        onConfirm={() => {
          void confirmSignOut();
        }}
        onCancel={() => {
          if (!signingOut) setShowSignOutDialog(false);
        }}
      />
    </div>
  );
}
