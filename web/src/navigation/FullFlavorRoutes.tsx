// Full-flavor route renderer (used only when VITE_STORE_EDITION=false).

import type { ReactNode } from "react";
import type { PlaybackTarget } from "../api/playback";
import { DownloadsApi } from "../api/downloads";
import { DownloadsScreen } from "../feature/downloads/DownloadsScreen";
import { ExploreScreen, type ExplorePosition } from "../feature/explore/ExploreScreen";
import { ExploreTitleScreen } from "../feature/explore/ExploreTitleScreen";
import { RequestsScreen } from "../feature/explore/RequestsScreen";
import type { SessionManager, SessionState } from "../session";
import type { TvRoute } from "./routes";

const ACTIVE_DOWNLOAD_STATES = new Set([
  "queued",
  "downloading",
  "verifying",
  "repairing",
  "extracting",
  "metadata",
  "checking",
]);

export interface FullFlavorRouteHandlers {
  explorePosition: { current: ExplorePosition | null };
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onPlay: (target: PlaybackTarget) => void;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onOpenExploreTitle: (mediaType: string, tmdbId: number) => void;
  onOpenRequests: () => void;
  onBack: () => void;
}

export function renderFullFlavorRoute(
  route: TvRoute,
  handlers: FullFlavorRouteHandlers,
): ReactNode {
  switch (route.kind) {
    case "explore":
      return (
        <ExploreScreen
          position={handlers.explorePosition}
          signedIn={handlers.signedIn}
          session={handlers.session}
          onOpenMovie={handlers.onOpenMovie}
          onOpenSeries={handlers.onOpenSeries}
          onOpenExploreTitle={handlers.onOpenExploreTitle}
          onOpenRequests={handlers.onOpenRequests}
        />
      );
    case "exploreTitle":
      return (
        <ExploreTitleScreen
          mediaType={route.mediaType}
          tmdbId={route.tmdbId}
          signedIn={handlers.signedIn}
          session={handlers.session}
          onPlay={handlers.onPlay}
          onOpenMovie={handlers.onOpenMovie}
          onOpenSeries={handlers.onOpenSeries}
          onOpenExploreTitle={handlers.onOpenExploreTitle}
          onBack={handlers.onBack}
        />
      );
    case "requests":
      return (
        <RequestsScreen
          signedIn={handlers.signedIn}
          session={handlers.session}
          onOpenMovie={handlers.onOpenMovie}
          onOpenSeries={handlers.onOpenSeries}
          onBack={handlers.onBack}
        />
      );
    case "downloads":
      return (
        <DownloadsScreen
          signedIn={handlers.signedIn}
          session={handlers.session}
          onOpenMovie={handlers.onOpenMovie}
          onOpenSeries={handlers.onOpenSeries}
        />
      );
    default:
      return null;
  }
}

export async function fetchActiveDownloadCount(
  signedIn: Extract<SessionState, { status: "signedIn" }>,
  signal?: AbortSignal,
): Promise<number> {
  const [usenet, torrents] = await Promise.all([
    DownloadsApi.listDownloads(signedIn.api, DownloadsApi.HISTORY_LIMIT, signal),
    DownloadsApi.listTorrents(signedIn.api, signal),
  ]);
  const uCount = usenet.filter((j) => ACTIVE_DOWNLOAD_STATES.has(j.status)).length;
  const tCount = torrents.filter((j) => ACTIVE_DOWNLOAD_STATES.has(j.status)).length;
  return uCount + tCount;
}
