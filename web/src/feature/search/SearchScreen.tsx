import { useEffect, useMemo, useRef, useState, type JSX, type KeyboardEvent } from "react";
import {
  ApiError,
  DiscoveryApi,
  libraryShortcut,
  isAbortError,
  type Movie,
  MoviesApi,
  Permissions,
  type SearchTitle,
  type Series,
  type StatusModel,
  statusForLibraryWord,
  TvApi,
} from "../../api";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { usePointerFocusHandlers, useTvFocus } from "../../ui/focus";
import { TvButton, TvMediaRail, TvPosterCard, TvStatePanel } from "../../ui/TvPrimitives";

export interface LibrarySearchHit {
  id: string;
  title: string;
  year: number;
  poster: string;
  rating: number | null;
  kind: "movie" | "tv";
  status: StatusModel | null;
  progress: number | null;
}

interface ScoredHit {
  tier: number;
  hit: LibrarySearchHit;
}

function matchTier(title: string, year: number, needle: string): number | null {
  const normalizedTitle = title.trim().toLowerCase();
  if (normalizedTitle === needle) return 0;
  if (normalizedTitle.startsWith(needle)) return 1;
  if (normalizedTitle.includes(needle)) return 2;
  if (year > 0 && String(year).includes(needle)) return 3;
  return null;
}

export function rankLibrarySearch(
  movies: Movie[],
  series: Series[],
  query: string,
  limit = 24,
): LibrarySearchHit[] {
  const needle = query.trim().toLowerCase();
  if (needle.length === 0 || limit <= 0) return [];

  const scored: ScoredHit[] = [];

  for (const movie of movies) {
    const title = movie.metadata.title;
    const year = movie.metadata.year;
    const tier = matchTier(title, year, needle);
    if (tier === null) continue;
    const hasFile = movie.files.some((f) => !f.missing);
    const status = FLAVOR.features.downloads
      ? statusForLibraryWord(movie.status, {
          progress: movie.progress,
          error: movie.error,
          releaseDate: movie.metadata.released,
        })
      : hasFile
        ? null
        : { label: "Unavailable", tone: "faint" as const };

    scored.push({
      tier,
      hit: {
        id: movie.id,
        title: title.trim() || "Untitled",
        year,
        poster: movie.metadata.poster,
        rating:
          movie.metadata.rating != null && movie.metadata.rating > 0 ? movie.metadata.rating : null,
        kind: "movie",
        status,
        progress:
          FLAVOR.features.downloads && movie.status === "downloading"
            ? (movie.progress ?? null)
            : null,
      },
    });
  }

  for (const show of series) {
    const title = show.metadata.title;
    const year = show.metadata.year;
    const tier = matchTier(title, year, needle);
    if (tier === null) continue;
    const status = FLAVOR.features.downloads
      ? statusForLibraryWord(show.status, {
          error: show.error,
          releaseDate: show.metadata.released,
        })
      : show.downloaded > 0
        ? null
        : { label: "Unavailable", tone: "faint" as const };

    scored.push({
      tier,
      hit: {
        id: show.id,
        title: title.trim() || "Untitled",
        year,
        poster: show.metadata.poster,
        rating:
          show.metadata.rating != null && show.metadata.rating > 0 ? show.metadata.rating : null,
        kind: "tv",
        status,
        progress: null,
      },
    });
  }

  scored.sort((a, b) => {
    if (a.tier !== b.tier) return a.tier - b.tier;
    const titleCmp = a.hit.title
      .toLowerCase()
      .localeCompare(b.hit.title.toLowerCase());
    if (titleCmp !== 0) return titleCmp;
    return b.hit.year - a.hit.year;
  });

  return scored.slice(0, limit).map((entry) => entry.hit);
}

function describeError(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    return error.message.trim() || fallback;
  }
  if (error instanceof Error && error.message.trim().length > 0) {
    return error.message;
  }
  return fallback;
}

export function SearchScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onOpenExploreTitle?: (mediaType: string, tmdbId: number) => void;
}): JSX.Element {
  const { signedIn, session, onOpenMovie, onOpenSeries, onOpenExploreTitle } = props;
  const pointer = usePointerFocusHandlers();
  const { focusElement } = useTvFocus();
  const inputRef = useRef<HTMLInputElement | null>(null);

  const canReadLibrary = useMemo(
    () =>
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_READ) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_READ)),
    [session, signedIn.user],
  );

  const canDiscover = useMemo(() => {
    if (!FLAVOR.features.explore || !onOpenExploreTitle || signedIn.user === null) return false;
    return (
      canReadLibrary ||
      session.can(Permissions.REQUESTS_READ) ||
      session.can(Permissions.REQUESTS_WRITE) ||
      signedIn.user.permissions.includes(Permissions.REQUESTS_READ) ||
      signedIn.user.permissions.includes(Permissions.REQUESTS_WRITE)
    );
  }, [canReadLibrary, onOpenExploreTitle, session, signedIn.user]);

  const [queryText, setQueryText] = useState("");
  const [settledQuery, setSettledQuery] = useState("");

  const [cachedMovies, setCachedMovies] = useState<Movie[]>([]);
  const [cachedSeries, setCachedSeries] = useState<Series[]>([]);
  const [libraryLoading, setLibraryLoading] = useState(false);
  const [libraryError, setLibraryError] = useState<string | null>(null);
  const [libraryRefreshTick, setLibraryRefreshTick] = useState(0);

  const [movieHits, setMovieHits] = useState<SearchTitle[]>([]);
  const [tvHits, setTvHits] = useState<SearchTitle[]>([]);
  const [discoveryLoading, setDiscoveryLoading] = useState(false);
  const [discoveryError, setDiscoveryError] = useState<string | null>(null);
  const [discoveryNotSetUp, setDiscoveryNotSetUp] = useState<string | null>(null);
  const [discoveryRetryTick, setDiscoveryRetryTick] = useState(0);

  const [openingImdbId, setOpeningImdbId] = useState<string | null>(null);
  const [resolveError, setResolveError] = useState<string | null>(null);

  const mountedRef = useRef(true);
  const resolveAbortRef = useRef<AbortController | null>(null);
  const hasCachedLibraryRef = useRef(false);
  hasCachedLibraryRef.current = cachedMovies.length > 0 || cachedSeries.length > 0;
  const connectionKey = `${signedIn.connection.serverUrl}|${signedIn.connection.token}`;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      resolveAbortRef.current?.abort();
    };
  }, []);

  useEffect(() => {
    setCachedMovies([]);
    setCachedSeries([]);
    setLibraryError(null);
    setLibraryLoading(false);
  }, [connectionKey]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) {
      setCachedMovies([]);
      setCachedSeries([]);
      setLibraryError(null);
      setLibraryLoading(false);
      return;
    }

    const controller = new AbortController();
    if (!hasCachedLibraryRef.current) {
      setLibraryLoading(true);
    }

    void (async () => {
      try {
        const [movies, series] = await Promise.all([
          MoviesApi.listMovies(signedIn.api, controller.signal),
          TvApi.listSeries(signedIn.api, controller.signal),
        ]);
        if (!mountedRef.current || controller.signal.aborted) return;
        setCachedMovies(movies);
        setCachedSeries(series);
        setLibraryError(null);
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || controller.signal.aborted) return;
        setLibraryError(describeError(err, "Could not load your library."));
      } finally {
        if (mountedRef.current && !controller.signal.aborted) {
          setLibraryLoading(false);
        }
      }
    })();

    return () => controller.abort();
  }, [canReadLibrary, connectionKey, libraryRefreshTick, signedIn.api, signedIn.user]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    return session.subscribeEvents((event) => {
      if (
        event.type === "resync" ||
        (event.type === "topicChanged" && (event.topic === "movies" || event.topic === "tv"))
      ) {
        setLibraryRefreshTick((t) => t + 1);
      }
    });
  }, [canReadLibrary, session, signedIn.user]);

  useEffect(() => {
    const trimmed = queryText.trim();
    if (trimmed.length === 0) {
      setSettledQuery("");
      return;
    }
    const timer = window.setTimeout(() => {
      setSettledQuery(trimmed);
    }, 400);
    return () => window.clearTimeout(timer);
  }, [queryText]);

  useEffect(() => {
    setResolveError(null);
    if (!FLAVOR.features.explore || !canDiscover || settledQuery.length === 0) {
      setMovieHits([]);
      setTvHits([]);
      setDiscoveryLoading(false);
      setDiscoveryError(null);
      setDiscoveryNotSetUp(null);
      return;
    }

    const controller = new AbortController();
    setDiscoveryLoading(true);
    setDiscoveryError(null);
    setDiscoveryNotSetUp(null);

    void (async () => {
      try {
        const [movies, tv] = await Promise.all([
          DiscoveryApi.searchTitles(signedIn.api, "movie", settledQuery, controller.signal),
          DiscoveryApi.searchTitles(signedIn.api, "tv", settledQuery, controller.signal),
        ]);
        if (!mountedRef.current || controller.signal.aborted) return;
        setMovieHits(movies);
        setTvHits(tv);
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || controller.signal.aborted) return;
        setMovieHits([]);
        setTvHits([]);
        if (err instanceof ApiError && err.status === 503) {
          setDiscoveryNotSetUp(
            err.message.trim() || "Discovery search is not set up on this server yet.",
          );
        } else {
          setDiscoveryError(describeError(err, "Search failed."));
        }
      } finally {
        if (mountedRef.current && !controller.signal.aborted) {
          setDiscoveryLoading(false);
        }
      }
    })();

    return () => controller.abort();
  }, [canDiscover, connectionKey, discoveryRetryTick, settledQuery, signedIn.api]);

  const activeQuery = queryText.trim();

  const libraryHits = useMemo(() => {
    if (!canReadLibrary || activeQuery.length === 0) return [];
    return rankLibrarySearch(cachedMovies, cachedSeries, activeQuery);
  }, [activeQuery, cachedMovies, cachedSeries, canReadLibrary]);

  const openSearchHit = async (mediaType: "movie" | "tv", hit: SearchTitle) => {
    if (!FLAVOR.features.explore || !onOpenExploreTitle) return;
    if (openingImdbId !== null || hit.imdbId.trim().length === 0) return;

    resolveAbortRef.current?.abort();
    const controller = new AbortController();
    resolveAbortRef.current = controller;

    setOpeningImdbId(hit.imdbId);
    setResolveError(null);
    try {
      const view = await DiscoveryApi.getTitleByImdb(
        signedIn.api,
        mediaType,
        hit.imdbId,
        controller.signal,
      );
      if (!mountedRef.current || controller.signal.aborted) return;
      const libraryId = libraryShortcut(view.card, session.can(Permissions.REQUESTS_WRITE));
      if (libraryId) {
        if (mediaType === "movie") onOpenMovie(libraryId);
        else onOpenSeries(libraryId);
      } else {
        const targetTmdbId = view.tmdbId > 0 ? view.tmdbId : view.card.tmdbId;
        onOpenExploreTitle(mediaType, targetTmdbId);
      }
    } catch (err) {
      if (isAbortError(err) || !mountedRef.current || controller.signal.aborted) return;
      setResolveError(describeError(err, `Could not open ${hit.title}.`));
    } finally {
      if (mountedRef.current && resolveAbortRef.current === controller) {
        resolveAbortRef.current = null;
        setOpeningImdbId(null);
      }
    }
  };

  if (signedIn.user === null) {
    if (signedIn.unreachable) {
      return (
        <TvStatePanel
          tone="error"
          title="Server unreachable"
          message={`Could not reach ${signedIn.connection.serverUrl}. Check your network and try again.`}
          actionLabel="Retry"
          onAction={() => session.recheckAuth()}
        />
      );
    }
    return <TvStatePanel tone="loading" title="Connecting to server…" />;
  }

  if (!canReadLibrary && !canDiscover) {
    return (
      <TvStatePanel
        tone="neutral"
        title="Search is not available for this account"
        message={
          FLAVOR.features.explore
            ? "Your account needs library or request access to search titles."
            : "Your account needs library access to search titles."
        }
      />
    );
  }

  const clearSearch = () => {
    setQueryText("");
    setSettledQuery("");
    setResolveError(null);
    focusElement(inputRef.current);
  };

  const onInputKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      e.preventDefault();
      setSettledQuery(queryText.trim());
    }
  };

  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const waitingForDebounce = canDiscover && activeQuery !== settledQuery;

  const isEmptyResult =
    activeQuery.length > 0 &&
    !libraryLoading &&
    libraryHits.length === 0 &&
    libraryError === null &&
    (!canDiscover ||
      (!discoveryLoading &&
        !waitingForDebounce &&
        movieHits.length === 0 &&
        tvHits.length === 0 &&
        discoveryError === null &&
        discoveryNotSetUp === null));

  return (
    <div style={{ paddingBottom: 48 }}>
      <header className="tv-page-header" style={{ display: "block" }}>
        <h1 className="tv-page-title">Search</h1>
        <p className="tv-page-subtitle">
          {canDiscover
            ? "Search movies and TV shows in your library or discover new titles."
            : "Search movies and TV shows in your library."}
        </p>
      </header>

      <div style={{ display: "flex", alignItems: "center", marginBottom: 36 }}>
        <div style={{ flex: 1, minWidth: 0 }}>
          <input
            ref={inputRef}
            type="search"
            className="tv-input"
            aria-label="Search movies and TV shows"
            data-focusable="true"
            data-focus-default="true"
            placeholder="Search movies, TV shows, or release year"
            autoComplete="off"
            spellCheck={false}
            value={queryText}
            onChange={(e) => setQueryText(e.target.value)}
            onKeyDown={onInputKeyDown}
            {...pointer}
          />
        </div>
        {queryText.length > 0 ? (
          <div style={{ marginLeft: 18, flexShrink: 0 }}>
            <TvButton label="Clear" variant="secondary" onClick={clearSearch} />
          </div>
        ) : null}
      </div>

      {resolveError ? (
        <div
          role="alert"
          className="tv-panel"
          style={{ borderColor: "rgba(255, 69, 58, 0.45)", padding: "20px 28px" }}
        >
          <div style={{ fontSize: 23, fontWeight: 700, color: "var(--color-destructive)" }}>
            Could not open title
          </div>
          <div style={{ marginTop: 6, fontSize: 21, color: "var(--color-muted-foreground)" }}>
            {resolveError}
          </div>
        </div>
      ) : null}

      {activeQuery.length === 0 ? (
        <TvStatePanel
          tone="neutral"
          title="Find movies and TV shows"
          message={
            canDiscover
              ? "Type a title or release year above to search your library and discover new titles."
              : "Type a title or release year above to search your library."
          }
        />
      ) : (
        <div>
          {canReadLibrary && libraryLoading && cachedMovies.length === 0 && cachedSeries.length === 0 ? (
            <TvStatePanel tone="loading" title="Loading library…" />
          ) : null}

          {canReadLibrary && libraryError && libraryHits.length === 0 ? (
            <TvStatePanel
              tone="error"
              title="Could not search your library"
              message={libraryError}
              actionLabel="Retry"
              onAction={() => setLibraryRefreshTick((t) => t + 1)}
            />
          ) : null}

          {libraryHits.length > 0 ? (
            <TvMediaRail title="In Your Library">
              {libraryHits.map((hit) => {
                const subtitle = [
                  hit.year > 0 ? String(hit.year) : null,
                  hit.kind === "movie" ? "Movie" : "TV Series",
                ]
                  .filter((v): v is string => Boolean(v))
                  .join(" · ");
                return (
                  <TvPosterCard
                    key={`${hit.kind}:${hit.id}`}
                    title={hit.title}
                    subtitle={subtitle}
                    serverUrl={serverUrl}
                    token={token}
                    posterUrl={hit.poster}
                    status={hit.status}
                    progress={hit.progress}
                    badge={hit.rating != null ? hit.rating.toFixed(1) : null}
                    onClick={() => {
                      if (hit.kind === "movie") onOpenMovie(hit.id);
                      else onOpenSeries(hit.id);
                    }}
                  />
                );
              })}
            </TvMediaRail>
          ) : null}

          {canDiscover && (discoveryLoading || waitingForDebounce) ? (
            <TvStatePanel tone="loading" title="Searching new titles…" />
          ) : null}

          {canDiscover && !discoveryLoading && !waitingForDebounce && discoveryNotSetUp ? (
            <div className="tv-panel" style={{ padding: "22px 28px" }}>
              <div style={{ fontSize: 24, fontWeight: 700 }}>Discovery search is not set up yet</div>
              <div style={{ marginTop: 6, fontSize: 22, color: "var(--color-muted-foreground)" }}>
                {discoveryNotSetUp}
              </div>
            </div>
          ) : null}

          {canDiscover && !discoveryLoading && !waitingForDebounce && discoveryError ? (
            <TvStatePanel
              tone="error"
              title="Could not search new titles"
              message={discoveryError}
              actionLabel="Retry"
              onAction={() => setDiscoveryRetryTick((t) => t + 1)}
            />
          ) : null}

          {canDiscover && !discoveryLoading && !waitingForDebounce && movieHits.length > 0 ? (
            <TvMediaRail title="Movies to Add / Request">
              {movieHits.map((hit) => {
                const subtitle = [
                  hit.year > 0 ? String(hit.year) : null,
                  openingImdbId === hit.imdbId ? "Opening…" : "Movie",
                ]
                  .filter((v): v is string => Boolean(v))
                  .join(" · ");
                return (
                  <TvPosterCard
                    key={`discover-movie:${hit.imdbId}:${hit.title}`}
                    title={hit.title.trim() || "Untitled"}
                    subtitle={subtitle}
                    serverUrl={serverUrl}
                    token={token}
                    posterUrl={hit.poster}
                    badge={hit.rating != null && hit.rating > 0 ? hit.rating.toFixed(1) : null}
                    onClick={() => {
                      void openSearchHit("movie", hit);
                    }}
                  />
                );
              })}
            </TvMediaRail>
          ) : null}

          {canDiscover && !discoveryLoading && !waitingForDebounce && tvHits.length > 0 ? (
            <TvMediaRail title="TV Series to Add / Request">
              {tvHits.map((hit) => {
                const subtitle =
                  [
                    hit.year > 0 ? String(hit.year) : null,
                    hit.totalSeasons != null && hit.totalSeasons > 0
                      ? `${hit.totalSeasons} ${hit.totalSeasons === 1 ? "season" : "seasons"}`
                      : null,
                    openingImdbId === hit.imdbId ? "Opening…" : null,
                  ]
                    .filter((v): v is string => Boolean(v))
                    .join(" · ") || "TV Series";
                return (
                  <TvPosterCard
                    key={`discover-tv:${hit.imdbId}:${hit.title}`}
                    title={hit.title.trim() || "Untitled"}
                    subtitle={subtitle}
                    serverUrl={serverUrl}
                    token={token}
                    posterUrl={hit.poster}
                    badge={hit.rating != null && hit.rating > 0 ? hit.rating.toFixed(1) : null}
                    onClick={() => {
                      void openSearchHit("tv", hit);
                    }}
                  />
                );
              })}
            </TvMediaRail>
          ) : null}

          {isEmptyResult ? (
            <TvStatePanel
              tone="neutral"
              title={`No matches for "${activeQuery}"`}
              message="Try a different title, spelling, or release year."
              actionLabel="Clear search"
              onAction={clearSearch}
            />
          ) : null}
        </div>
      )}
    </div>
  );
}
