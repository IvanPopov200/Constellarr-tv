// Top-level 10-foot TV navigation shell mirrored from navigation/TvAppShell.kt.
// Handles collapsible left rail, hash routing, active download badge (full flavor only),
// Back-key stack navigation, and LG/Samsung store-compliant exit confirmation dialog.

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { ExplorePosition } from "../feature/explore/ExploreScreen";
import { fetchActiveDownloadCount, renderFullFlavorRoute } from "@flavor-routes";
import { Permissions } from "../api/auth";
import type { PlaybackTarget } from "../api/playback";
import { FLAVOR } from "../config/flavor";
import { HomeScreen } from "../feature/home/HomeScreen";
import { LibraryScreen } from "../feature/library/LibraryScreen";
import { MovieDetailScreen } from "../feature/library/MovieDetailScreen";
import { SeriesDetailScreen } from "../feature/library/SeriesDetailScreen";
import { AccountScreen } from "../feature/onboarding/AccountScreen";
import { PlayerScreen } from "../feature/player/PlayerScreen";
import { SearchScreen } from "../feature/search/SearchScreen";
import type { PlatformAdapter } from "../platform/types";
import type { SessionManager, SessionState } from "../session";
import { ConstellarrBrandMark } from "../ui/BrandMark";
import { useBackHandler, usePointerFocusHandlers, useTvFocus } from "../ui/focus";
import type { TvPreferences } from "../ui/preferences";
import { TvAvatar, TvConfirmDialog } from "../ui/TvPrimitives";
import { isTopLevelRoute, parseHashToRoute, routeToHash, type TopTab, type TvRoute } from "./routes";

interface NavDestination {
  id: TopTab;
  label: string;
  route: TvRoute;
}

function RailIcon({ kind }: { kind: TopTab }) {
  switch (kind) {
    case "search":
      return (
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <circle cx="11" cy="11" r="7" />
          <line x1="20" y1="20" x2="16.2" y2="16.2" />
        </svg>
      );
    case "home":
      return (
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M3 10.5 L12 3 L21 10.5" />
          <path d="M5 9.5 V20 H19 V9.5" />
        </svg>
      );
    case "library":
      return (
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <rect x="3" y="5" width="18" height="14" rx="2" />
          <polygon points="10,9 15,12 10,15" fill="currentColor" stroke="none" />
        </svg>
      );
    case "explore":
      return (
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <polygon points="15.5,8.5 13.5,13.5 8.5,15.5 10.5,10.5" fill="currentColor" stroke="none" />
        </svg>
      );
    case "downloads":
      return (
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M12 4 V15" />
          <path d="M7.5 11 L12 15.5 L16.5 11" />
          <path d="M5 19 H19" />
        </svg>
      );
    case "account":
      return null;
  }
}

function NavRailButton({
  dest,
  selected,
  expanded,
  badgeCount,
  onSelect,
}: {
  dest: NavDestination;
  selected: boolean;
  expanded: boolean;
  badgeCount: number;
  onSelect: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  return (
    <button
      type="button"
      data-focusable="true"
      aria-current={selected ? "page" : undefined}
      aria-label={dest.label}
      className={`tv-nav__item ${selected ? "tv-nav__item--selected" : ""}`}
      onClick={onSelect}
      {...pointer}
    >
      <span className="tv-nav__icon">
        <RailIcon kind={dest.id} />
        {!expanded && badgeCount > 0 ? <span className="tv-nav__dot" aria-hidden="true" /> : null}
      </span>
      {expanded ? <span className="tv-nav__label">{dest.label}</span> : null}
      {expanded && badgeCount > 0 ? (
        <span className="tv-nav__badge tabular-nums">{badgeCount}</span>
      ) : null}
    </button>
  );
}

export function TvAppShell({
  signedIn,
  session,
  sseConnected,
  platform,
  preferences,
  onPreferencesChange,
}: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  sseConnected: boolean;
  platform: PlatformAdapter;
  preferences: TvPreferences;
  onPreferencesChange: (next: TvPreferences) => void;
}) {
  const allowFullFlavor = !FLAVOR.storeEdition;
  const [history, setHistory] = useState<TvRoute[]>(() => [
    parseHashToRoute(window.location.hash, allowFullFlavor),
  ]);
  const [railExpanded, setRailExpanded] = useState(false);
  const [activeDownloads, setActiveDownloads] = useState(0);
  const [exitConfirmOpen, setExitConfirmOpen] = useState(false);

  const explorePosition = useRef<ExplorePosition | null>(null);
  const mainRef = useRef<HTMLDivElement | null>(null);
  const { focusFirstInScope, cursorVisible } = useTvFocus();
  const pointerHandlers = usePointerFocusHandlers();

  const currentRoute = useMemo<TvRoute>(
    () => history[history.length - 1] ?? { kind: "home" },
    [history],
  );
  const showRail = isTopLevelRoute(currentRoute);

  const syncHash = useCallback((route: TvRoute) => {
    const targetHash = routeToHash(route);
    if (window.location.hash !== targetHash) {
      window.location.hash = targetHash;
    }
  }, []);

  const navigateTop = useCallback(
    (route: TvRoute) => {
      explorePosition.current = null;
      setHistory([route]);
      syncHash(route);
      window.requestAnimationFrame(() => {
        focusFirstInScope(mainRef.current);
      });
    },
    [focusFirstInScope, syncHash],
  );

  const pushRoute = useCallback(
    (route: TvRoute) => {
      setHistory((prev) => {
        const next = [...prev, route];
        return next.length > 20 ? next.slice(next.length - 20) : next;
      });
      syncHash(route);
    },
    [syncHash],
  );

  const replaceTopRoute = useCallback(
    (route: TvRoute) => {
      setHistory((prev) => {
        if (prev.length === 0) return [route];
        return [...prev.slice(0, prev.length - 1), route];
      });
      syncHash(route);
    },
    [syncHash],
  );

  const popRoute = useCallback(() => {
    setHistory((prev) => {
      if (prev.length <= 1) {
        syncHash({ kind: "home" });
        return [{ kind: "home" }];
      }
      const next = prev.slice(0, prev.length - 1);
      syncHash(next[next.length - 1] ?? { kind: "home" });
      return next;
    });
  }, [syncHash]);

  // Move focus cleanly into content area on route transitions (skip player which owns its own focus).
  useEffect(() => {
    if (currentRoute.kind === "playerMovie" || currentRoute.kind === "playerEpisode") return;
    const id = window.requestAnimationFrame(() => {
      const active = document.activeElement;
      if (!active || active === document.body || !mainRef.current?.contains(active)) {
        focusFirstInScope(mainRef.current);
      }
    });
    return () => window.cancelAnimationFrame(id);
  }, [currentRoute, focusFirstInScope]);

  // Top-level Back handler: non-Home tabs jump to Home; Home prompts to exit app cleanly.
  useBackHandler(() => {
    if (history.length > 1) {
      popRoute();
      return true;
    }
    if (currentRoute.kind !== "home") {
      navigateTop({ kind: "home" });
      return true;
    }
    setExitConfirmOpen(true);
    return true;
  }, showRail && !exitConfirmOpen);

  const canExplore =
    FLAVOR.features.explore &&
    (signedIn.user === null ||
      session.can(Permissions.LIBRARY_READ) ||
      session.can(Permissions.REQUESTS_READ) ||
      session.can(Permissions.REQUESTS_WRITE));

  const canDownloads =
    FLAVOR.features.downloads &&
    (signedIn.user === null || session.can(Permissions.DOWNLOADS_READ));

  // Advisory active-download badge (full flavor only; compile-time no-op in store edition).
  useEffect(() => {
    if (!canDownloads || signedIn.user === null) {
      setActiveDownloads(0);
      return;
    }
    let alive = true;
    let controller = new AbortController();

    const refresh = () => {
      controller.abort();
      controller = new AbortController();
      void fetchActiveDownloadCount(signedIn, controller.signal)
        .then((count) => {
          if (alive) setActiveDownloads(count);
        })
        .catch(() => undefined);
    };

    refresh();
    const unsub = session.subscribeEvents((ev) => {
      if (
        ev.type === "resync" ||
        (ev.type === "topicChanged" && (ev.topic === "downloads" || ev.topic === "torrents"))
      ) {
        refresh();
      }
    });
    const pollId = !sseConnected ? window.setInterval(refresh, 15_000) : null;

    return () => {
      alive = false;
      controller.abort();
      unsub();
      if (pollId !== null) window.clearInterval(pollId);
    };
  }, [canDownloads, session, signedIn, sseConnected]);

  const destinations = useMemo<NavDestination[]>(() => {
    const items: NavDestination[] = [
      { id: "search", label: "Search", route: { kind: "search" } },
      { id: "home", label: "Home", route: { kind: "home" } },
      { id: "library", label: "Library", route: { kind: "library" } },
    ];
    if (canExplore) {
      items.push({ id: "explore", label: "Explore", route: { kind: "explore" } });
    }
    if (canDownloads) {
      items.push({ id: "downloads", label: "Downloads", route: { kind: "downloads" } });
    }
    return items;
  }, [canDownloads, canExplore]);

  const openPlayer = useCallback(
    (target: PlaybackTarget) => {
      if (target.kind === "movie") {
        pushRoute({ kind: "playerMovie", movieId: target.id });
      } else {
        pushRoute({
          kind: "playerEpisode",
          seriesId: target.seriesId,
          episodeId: target.episodeId,
        });
      }
    },
    [pushRoute],
  );

  const openMovie = useCallback((id: string) => pushRoute({ kind: "movie", movieId: id }), [pushRoute]);
  const openSeries = useCallback((id: string) => pushRoute({ kind: "series", seriesId: id }), [pushRoute]);
  const openExploreTitle = useCallback(
    (mediaType: string, tmdbId: number) => pushRoute({ kind: "exploreTitle", mediaType, tmdbId }),
    [pushRoute],
  );
  const openRequests = useCallback(() => pushRoute({ kind: "requests" }), [pushRoute]);

  const accountLabel = signedIn.user?.name?.trim() || "Account";

  const renderContent = () => {
    switch (currentRoute.kind) {
      case "home":
        return (
          <HomeScreen
            signedIn={signedIn}
            session={session}
            onPlay={openPlayer}
            onOpenMovie={openMovie}
            onOpenSeries={openSeries}
            onNavigateLibrary={() => navigateTop({ kind: "library" })}
            onNavigateExplore={canExplore ? () => navigateTop({ kind: "explore" }) : undefined}
            onNavigateDownloads={canDownloads ? () => navigateTop({ kind: "downloads" }) : undefined}
          />
        );
      case "library":
        return (
          <LibraryScreen
            signedIn={signedIn}
            session={session}
            onOpenMovie={openMovie}
            onOpenSeries={openSeries}
          />
        );
      case "search":
        return (
          <SearchScreen
            signedIn={signedIn}
            session={session}
            onOpenMovie={openMovie}
            onOpenSeries={openSeries}
            onOpenExploreTitle={canExplore ? openExploreTitle : undefined}
          />
        );
      case "account":
        return (
          <AccountScreen
            signedIn={signedIn}
            session={session}
            sseConnected={sseConnected}
            preferences={preferences}
            onPreferencesChange={onPreferencesChange}
            platform={platform}
          />
        );
      case "movie":
        return (
          <MovieDetailScreen
            movieId={currentRoute.movieId}
            signedIn={signedIn}
            session={session}
            onPlay={openPlayer}
            onBack={popRoute}
          />
        );
      case "series":
        return (
          <SeriesDetailScreen
            seriesId={currentRoute.seriesId}
            signedIn={signedIn}
            session={session}
            onPlay={openPlayer}
            onBack={popRoute}
          />
        );
      case "playerMovie":
        return (
          <PlayerScreen
            target={{ kind: "movie", id: currentRoute.movieId }}
            signedIn={signedIn}
            platform={platform}
            preferences={preferences}
            onPlayNextEpisode={() => undefined}
            onClose={popRoute}
          />
        );
      case "playerEpisode":
        return (
          <PlayerScreen
            target={{
              kind: "episode",
              seriesId: currentRoute.seriesId,
              episodeId: currentRoute.episodeId,
            }}
            signedIn={signedIn}
            platform={platform}
            preferences={preferences}
            onPlayNextEpisode={(seriesId, nextEpisodeId) =>
              replaceTopRoute({ kind: "playerEpisode", seriesId, episodeId: nextEpisodeId })
            }
            onClose={popRoute}
          />
        );
      case "explore":
      case "exploreTitle":
      case "requests":
      case "downloads":
        return renderFullFlavorRoute(currentRoute, {
          explorePosition,
          signedIn,
          session,
          onPlay: openPlayer,
          onOpenMovie: openMovie,
          onOpenSeries: openSeries,
          onOpenExploreTitle: openExploreTitle,
          onOpenRequests: openRequests,
          onBack: popRoute,
        });
    }
  };

  return (
    <div className="tv-shell">
      {showRail ? (
        <nav
          aria-label="Primary navigation"
          className={`tv-nav ${railExpanded ? "tv-nav--expanded" : ""}`}
          onFocus={() => setRailExpanded(true)}
          onBlur={(e) => {
            if (!e.currentTarget.contains(e.relatedTarget as Node | null)) {
              setRailExpanded(false);
            }
          }}
          onMouseEnter={() => {
            if (cursorVisible) setRailExpanded(true);
          }}
          onMouseLeave={() => {
            if (cursorVisible) setRailExpanded(false);
          }}
        >
          <div className="tv-nav__brand">
            <ConstellarrBrandMark size={38} />
            {railExpanded ? <span className="tv-nav__brand-name">Constellarr</span> : null}
          </div>

          <div className="tv-nav__items">
            {destinations.map((dest) => (
              <NavRailButton
                key={dest.id}
                dest={dest}
                selected={currentRoute.kind === dest.id}
                expanded={railExpanded}
                badgeCount={dest.id === "downloads" ? activeDownloads : 0}
                onSelect={() => navigateTop(dest.route)}
              />
            ))}
          </div>

          <button
            type="button"
            data-focusable="true"
            aria-current={currentRoute.kind === "account" ? "page" : undefined}
            aria-label={accountLabel}
            className={`tv-nav__item ${currentRoute.kind === "account" ? "tv-nav__item--selected" : ""}`}
            onClick={() => navigateTop({ kind: "account" })}
            {...pointerHandlers}
          >
            <span className="tv-nav__icon">
              <TvAvatar name={accountLabel} size={38} />
              <span
                className={`tv-nav__dot ${sseConnected ? "tv-nav__dot--success" : ""}`}
                aria-hidden="true"
              />
            </span>
            {railExpanded ? <span className="tv-nav__label">{accountLabel}</span> : null}
          </button>
        </nav>
      ) : null}

      <main ref={mainRef} className="tv-main">
        {renderContent()}
      </main>

      <TvConfirmDialog
        open={exitConfirmOpen}
        title="Exit Constellarr TV?"
        message="Press Exit to close the app and return to your TV home screen."
        confirmLabel="Exit"
        cancelLabel="Stay"
        onConfirm={() => {
          setExitConfirmOpen(false);
          platform.exitApp();
        }}
        onCancel={() => setExitConfirmOpen(false)}
      />
    </div>
  );
}
