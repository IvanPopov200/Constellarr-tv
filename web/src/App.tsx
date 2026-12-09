import { useEffect, useMemo, useState } from "react";
import { ArtworkBlobCache } from "./api/artwork";
import { FLAVOR } from "./config/flavor";
import { ConnectScreen } from "./feature/onboarding/ConnectScreen";
import { TvAppShell } from "./navigation/TvAppShell";
import { createPlatformAdapter } from "./platform";
import { LocalStorageCredentialStore, SessionManager, type SessionState } from "./session";
import { TvFocusProvider, useBackHandler } from "./ui/focus";
import { loadTvPreferences, saveTvPreferences, type TvPreferences } from "./ui/preferences";
import { ArtworkCacheProvider } from "./ui/TvImage";
import { TvConfirmDialog, TvStatePanel } from "./ui/TvPrimitives";

function SignedOutRoot({
  session,
  platform,
  savedProblem,
}: {
  session: SessionManager;
  platform: ReturnType<typeof createPlatformAdapter>;
  savedProblem: string | null;
}) {
  const [exitOpen, setExitOpen] = useState(false);

  useBackHandler(() => {
    setExitOpen(true);
    return true;
  }, !exitOpen);

  return (
    <div style={{ width: "100%", height: "100%" }}>
      <ConnectScreen session={session} platform={platform} savedProblem={savedProblem} />
      <TvConfirmDialog
        open={exitOpen}
        title="Exit Constellarr TV?"
        message="Press Exit to close the app and return to your TV home screen."
        confirmLabel="Exit"
        cancelLabel="Stay"
        onConfirm={() => {
          setExitOpen(false);
          platform.exitApp();
        }}
        onCancel={() => setExitOpen(false)}
      />
    </div>
  );
}

export function App() {
  const platform = useMemo(() => createPlatformAdapter(FLAVOR.platform), []);
  const session = useMemo(
    () => new SessionManager({ store: new LocalStorageCredentialStore() }),
    [],
  );
  const artworkCache = useMemo(() => new ArtworkBlobCache(), []);

  const [state, setState] = useState<SessionState>(session.state);
  const [sseConnected, setSseConnected] = useState<boolean>(session.sseConnected);
  const [preferences, setPreferences] = useState<TvPreferences>(() => loadTvPreferences());

  useEffect(() => {
    const teardownPlatform = platform.init();
    const unsubLifecycle = platform.onLifecycleChange((foreground) => {
      if (foreground) {
        session.onForeground();
      } else {
        session.onBackground();
      }
    });
    const unsubState = session.subscribeState((next) => {
      setState(next);
      if (next.status === "signedOut") {
        artworkCache.clear();
      }
    });
    const unsubSse = session.subscribeSse(setSseConnected);

    setState(session.state);
    setSseConnected(session.sseConnected);

    return () => {
      unsubSse();
      unsubState();
      unsubLifecycle();
      teardownPlatform();
      artworkCache.clear();
      session.dispose();
    };
  }, [artworkCache, platform, session]);

  const handlePreferencesChange = (next: TvPreferences) => {
    setPreferences(next);
    saveTvPreferences(next);
  };

  return (
    <TvFocusProvider platform={platform}>
      <ArtworkCacheProvider cache={artworkCache}>
        {state.status === "loading" ? (
          <main className="tv-main">
            <TvStatePanel title="Constellarr TV" message="Loading saved connection…" tone="loading" />
          </main>
        ) : state.status === "signedOut" ? (
          <SignedOutRoot
            session={session}
            platform={platform}
            savedProblem={state.savedProblem}
          />
        ) : (
          <TvAppShell
            signedIn={state}
            session={session}
            sseConnected={sseConnected}
            platform={platform}
            preferences={preferences}
            onPreferencesChange={handlePreferencesChange}
          />
        )}
      </ArtworkCacheProvider>
    </TvFocusProvider>
  );
}
