import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  isAbortError,
  type MediaFile,
  type Movie,
  MoviesApi,
  parseIsoDate,
  Permissions,
  type Series,
  type StatusModel,
  statusForLibraryWord,
  type TransferProgress,
  TvApi,
} from "../../api";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { usePointerFocusHandlers } from "../../ui/focus";
import { TvButton, TvPosterCard, TvStatePanel } from "../../ui/TvPrimitives";

const POLL_INTERVAL_MS = 20_000;

type LibraryTab = "movies" | "tv";
type TitleState =
  | "downloaded"
  | "upgrade"
  | "missing"
  | "soon"
  | "downloading"
  | "importing"
  | "paused"
  | "failed"
  | "unmonitored";

type LibraryStatusFilter = "all" | "downloaded" | "missing" | "downloading" | "unmonitored";
type LibrarySort = "recentlyAdded" | "title" | "year" | "rating";

interface LibraryCardItem {
  id: string;
  kind: LibraryTab;
  title: string;
  year: number;
  poster: string;
  state: TitleState;
  status: StatusModel | null;
  addedAt: string;
  rating: number | null;
  progress: number | null;
  playable: boolean;
}

const SORT_ORDER: LibrarySort[] = ["recentlyAdded", "title", "year", "rating"];

const SORT_LABELS: Record<LibrarySort, string> = {
  recentlyAdded: "Recently Added",
  title: "Title A–Z",
  year: "Year",
  rating: "Rating",
};

const RUNNING_STATES: Record<string, TitleState> = {
  queued: "downloading",
  downloading: "downloading",
  importing: "importing",
  paused: "paused",
  failed: "failed",
  "import-failed": "failed",
};

function describeError(error: unknown): string {
  if (error instanceof ApiError) {
    return error.message.trim() || `The server answered ${error.status}.`;
  }
  if (error instanceof Error && error.message.trim().length > 0) {
    return error.message;
  }
  return "Something went wrong.";
}

function usableFiles(files: MediaFile[]): MediaFile[] {
  return files.filter((f) => !f.missing);
}

function parseTimestamp(iso: string | null | undefined): number | null {
  const date = parseIsoDate(iso);
  return date ? date.getTime() : null;
}

function compareNullableDescending(left: number | null, right: number | null): number {
  if (left === null && right === null) return 0;
  if (left === null) return 1;
  if (right === null) return -1;
  return right - left;
}

function movieState(movie: Movie): TitleState {
  const running = RUNNING_STATES[movie.status];
  if (running) return running;
  switch (movie.status) {
    case "available":
      return movie.monitored ? "downloaded" : "unmonitored";
    case "cutoff-unmet":
      return "upgrade";
    case "wanted":
      return "missing";
    case "missing":
      return "soon";
    case "unmonitored":
      return "unmonitored";
    default:
      break;
  }
  if (!movie.monitored) return "unmonitored";
  return usableFiles(movie.files).length > 0 ? "downloaded" : "missing";
}

function seriesState(show: Series): TitleState {
  const running = RUNNING_STATES[show.status];
  if (running) return running;
  if (!show.monitored) return "unmonitored";
  const hasMissing =
    show.episodes.length > 0
      ? show.episodes.some((ep) => {
          if (ep.status === "wanted") return true;
          if (ep.status === "available" || ep.status === "cutoff-unmet" || ep.status === "unmonitored" || ep.status === "missing") {
            return false;
          }
          return usableFiles(ep.files).length === 0 && ep.monitored;
        })
      : (show.missing ?? (show.downloaded < show.total ? show.wanted : 0)) > 0;
  if (hasMissing) return "missing";
  if (show.wanted > 0 || show.status === "cutoff-unmet") return "upgrade";
  return show.downloaded > 0 ? "downloaded" : "soon";
}

function statusForTitleState(
  state: TitleState,
  options: { progress?: number | null; releaseDate?: string | null; error?: string | null } = {},
): StatusModel | null {
  switch (state) {
    case "downloaded":
      return statusForLibraryWord("downloaded");
    case "upgrade":
      return statusForLibraryWord("upgrade_wanted");
    case "missing":
      return statusForLibraryWord("missing");
    case "soon":
      return statusForLibraryWord("coming_soon", { releaseDate: options.releaseDate });
    case "downloading":
      return statusForLibraryWord("downloading", { progress: options.progress });
    case "importing":
      return statusForLibraryWord("importing");
    case "paused":
      return statusForLibraryWord("paused");
    case "failed":
      return statusForLibraryWord("failed", { error: options.error });
    case "unmonitored":
      return statusForLibraryWord("unmonitored");
  }
}

function matchesFilter(item: LibraryCardItem, filter: LibraryStatusFilter): boolean {
  if (filter === "all") return true;
  if (!FLAVOR.features.downloads) {
    return filter === "downloaded" ? item.playable : true;
  }
  switch (filter) {
    case "downloaded":
      return item.state === "downloaded" || item.state === "upgrade";
    case "missing":
      return item.state === "missing" || item.state === "failed";
    case "downloading":
      return item.state === "downloading" || item.state === "importing" || item.state === "paused";
    case "unmonitored":
      return item.state === "unmonitored";
  }
}

function patchMovieProgressMap(
  current: Record<string, number>,
  movies: Movie[],
  transfer: TransferProgress,
): Record<string, number> {
  if (!transfer.id.trim() || !Number.isFinite(transfer.percent)) return current;
  const whole = Math.floor(Math.max(0, Math.min(100, transfer.percent)));
  if (current[transfer.id] === whole) return current;
  const matches = movies.some((m) => m.jobId === transfer.id && m.status === "downloading");
  if (!matches) return current;
  return { ...current, [transfer.id]: whole };
}

export function LibraryScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
}): JSX.Element {
  const { signedIn, session, onOpenMovie, onOpenSeries } = props;
  const pointer = usePointerFocusHandlers();

  const canReadLibrary = useMemo(
    () =>
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_READ) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_READ)),
    [session, signedIn.user],
  );

  const [selectedTab, setSelectedTab] = useState<LibraryTab>("movies");
  const [selectedFilter, setSelectedFilter] = useState<LibraryStatusFilter>("all");
  const [selectedSort, setSelectedSort] = useState<LibrarySort>("recentlyAdded");

  const [movies, setMovies] = useState<Movie[]>([]);
  const [series, setSeries] = useState<Series[]>([]);
  const [livePercents, setLivePercents] = useState<Record<string, number>>({});
  const [loaded, setLoaded] = useState(false);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sseConnected, setSseConnected] = useState<boolean>(() => session.sseConnected);

  const mountedRef = useRef(true);
  const moviesRef = useRef<Movie[]>([]);
  moviesRef.current = movies;
  const connectionKey = `${signedIn.connection.serverUrl}|${signedIn.connection.token}`;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setMovies([]);
    setSeries([]);
    setLivePercents({});
    setLoaded(false);
    setLoading(false);
    setError(null);
  }, [connectionKey]);

  useEffect(() => {
    setSseConnected(session.sseConnected);
    return session.subscribeSse(setSseConnected);
  }, [session]);

  const loadLibrary = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!canReadLibrary) return;
      if (!silent) {
        setLoading(true);
        setError(null);
      }
      try {
        const [movieList, seriesList] = await Promise.all([
          MoviesApi.listMovies(signedIn.api, signal),
          TvApi.listSeries(signedIn.api, signal),
        ]);
        if (!mountedRef.current || signal?.aborted) return;
        setMovies(movieList);
        setSeries(seriesList);
        setLoaded(true);
        setLoading(false);
        setError(null);
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setLoading(false);
        setError(describeError(err));
      }
    },
    [canReadLibrary, signedIn.api],
  );

  const loadMoviesOnly = useCallback(async () => {
    if (!canReadLibrary) return;
    try {
      const next = await MoviesApi.listMovies(signedIn.api);
      if (!mountedRef.current) return;
      setMovies(next);
      setLoaded(true);
      setError(null);
    } catch (err) {
      if (isAbortError(err) || !mountedRef.current) return;
      setError((prev) => prev ?? describeError(err));
    }
  }, [canReadLibrary, signedIn.api]);

  const loadSeriesOnly = useCallback(async () => {
    if (!canReadLibrary) return;
    try {
      const next = await TvApi.listSeries(signedIn.api);
      if (!mountedRef.current) return;
      setSeries(next);
      setLoaded(true);
      setError(null);
    } catch (err) {
      if (isAbortError(err) || !mountedRef.current) return;
      setError((prev) => prev ?? describeError(err));
    }
  }, [canReadLibrary, signedIn.api]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    const controller = new AbortController();
    void loadLibrary(false, controller.signal);
    return () => controller.abort();
  }, [canReadLibrary, connectionKey, loadLibrary, signedIn.user]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    return session.subscribeEvents((event) => {
      if (event.type === "progress") {
        if (FLAVOR.features.downloads) {
          setLivePercents((prev) =>
            patchMovieProgressMap(prev, moviesRef.current, event.transfer),
          );
        }
        return;
      }
      if (event.type === "topicChanged") {
        if (event.topic === "movies") {
          void loadMoviesOnly();
        } else if (event.topic === "tv") {
          void loadSeriesOnly();
        } else if (
          FLAVOR.features.downloads &&
          (event.topic === "downloads" || event.topic === "torrents")
        ) {
          void loadLibrary(true);
        }
        return;
      }
      if (event.type === "resync") {
        void loadLibrary(true);
      }
    });
  }, [canReadLibrary, loadLibrary, loadMoviesOnly, loadSeriesOnly, session, signedIn.user]);

  useEffect(() => {
    if (sseConnected || signedIn.user === null || !canReadLibrary) return;
    const timer = window.setInterval(() => {
      void loadLibrary(true);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [canReadLibrary, loadLibrary, signedIn.user, sseConnected]);

  const filterOptions = useMemo<Array<{ id: LibraryStatusFilter; label: string }>>(() => {
    if (!FLAVOR.features.downloads) {
      return [
        { id: "all", label: "All" },
        { id: "downloaded", label: "Available" },
      ];
    }
    return [
      { id: "all", label: "All" },
      { id: "downloaded", label: "Downloaded" },
      { id: "missing", label: "Missing" },
      { id: "downloading", label: "Downloading" },
      { id: "unmonitored", label: "Unmonitored" },
    ];
  }, []);

  const allTabCards = useMemo<LibraryCardItem[]>(() => {
    if (selectedTab === "movies") {
      return movies.map((movie) => {
        const state = movieState(movie);
        const playable = usableFiles(movie.files).length > 0;
        const effectivePercent =
          movie.status === "downloading" && movie.jobId
            ? (livePercents[movie.jobId] ?? movie.progress ?? null)
            : (movie.progress ?? null);
        const fullStatus = statusForTitleState(state, {
          progress: effectivePercent,
          releaseDate: movie.metadata.released,
          error: movie.error,
        });
        const cardStatus = !FLAVOR.features.downloads
          ? playable
            ? null
            : { label: "Unavailable", tone: "faint" as const }
          : state === "downloaded"
            ? null
            : fullStatus;
        return {
          id: movie.id,
          kind: "movies",
          title: movie.metadata.title.trim() || "Untitled",
          year: movie.metadata.year,
          poster: movie.metadata.poster,
          state,
          status: cardStatus,
          addedAt: movie.addedAt,
          rating: movie.metadata.rating != null && movie.metadata.rating > 0 ? movie.metadata.rating : null,
          progress: FLAVOR.features.downloads && movie.status === "downloading" ? effectivePercent : null,
          playable,
        };
      });
    }

    return series.map((show) => {
      const state = seriesState(show);
      const playable = show.downloaded > 0;
      const fullStatus = statusForTitleState(state, { error: show.error });
      const cardStatus = !FLAVOR.features.downloads
        ? playable
          ? null
          : { label: "Unavailable", tone: "faint" as const }
        : state === "downloaded"
          ? null
          : fullStatus;
      return {
        id: show.id,
        kind: "tv",
        title: show.metadata.title.trim() || "Untitled",
        year: show.metadata.year,
        poster: show.metadata.poster,
        state,
        status: cardStatus,
        addedAt: show.addedAt,
        rating: show.metadata.rating != null && show.metadata.rating > 0 ? show.metadata.rating : null,
        progress: null,
        playable,
      };
    });
  }, [livePercents, movies, selectedTab, series]);

  const filterCounts = useMemo(() => {
    const counts: Record<LibraryStatusFilter, number> = {
      all: allTabCards.length,
      downloaded: 0,
      missing: 0,
      downloading: 0,
      unmonitored: 0,
    };
    for (const card of allTabCards) {
      if (matchesFilter(card, "downloaded")) counts.downloaded += 1;
      if (matchesFilter(card, "missing")) counts.missing += 1;
      if (matchesFilter(card, "downloading")) counts.downloading += 1;
      if (matchesFilter(card, "unmonitored")) counts.unmonitored += 1;
    }
    return counts;
  }, [allTabCards]);

  const visibleCards = useMemo(() => {
    const filtered = allTabCards.filter((card) => matchesFilter(card, selectedFilter));
    const byTitle = (a: LibraryCardItem, b: LibraryCardItem) =>
      a.title.localeCompare(b.title, undefined, { sensitivity: "base" });

    return [...filtered].sort((a, b) => {
      if (selectedSort === "title") {
        return byTitle(a, b);
      }
      if (selectedSort === "recentlyAdded") {
        const diff = compareNullableDescending(
          parseTimestamp(a.addedAt),
          parseTimestamp(b.addedAt),
        );
        return diff !== 0 ? diff : byTitle(a, b);
      }
      if (selectedSort === "year") {
        const diff = compareNullableDescending(
          a.year > 0 ? a.year : null,
          b.year > 0 ? b.year : null,
        );
        return diff !== 0 ? diff : byTitle(a, b);
      }
      const diff = compareNullableDescending(a.rating, b.rating);
      return diff !== 0 ? diff : byTitle(a, b);
    });
  }, [allTabCards, selectedFilter, selectedSort]);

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

  if (!canReadLibrary) {
    return (
      <TvStatePanel
        tone="neutral"
        title="Library access denied"
        message="Your account does not have permission to view the library. Ask an administrator to grant library access."
      />
    );
  }

  const cycleSort = () => {
    const idx = SORT_ORDER.indexOf(selectedSort);
    const next = SORT_ORDER[(idx + 1) % SORT_ORDER.length] ?? "recentlyAdded";
    setSelectedSort(next);
  };

  const activeFilterLabel =
    filterOptions.find((f) => f.id === selectedFilter)?.label ?? "All";
  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const countNoun =
    selectedTab === "movies"
      ? visibleCards.length === 1
        ? "movie"
        : "movies"
      : visibleCards.length === 1
        ? "TV show"
        : "TV shows";

  return (
    <div>
      <header className="tv-page-header">
        <div style={{ display: "flex", alignItems: "center", flexWrap: "wrap" }}>
          <h1 className="tv-page-title" style={{ marginRight: 32 }}>
            Library
          </h1>
          <button
            type="button"
            data-focusable="true"
            data-focus-default="true"
            className={`tv-chip ${selectedTab === "movies" ? "tv-chip--active" : ""}`}
            style={{ marginBottom: 0 }}
            onClick={() => setSelectedTab("movies")}
            {...pointer}
          >
            <span>Movies</span>
            {loaded ? (
              <span className="tabular-nums" style={{ marginLeft: 10, opacity: 0.78 }}>
                {movies.length}
              </span>
            ) : null}
          </button>
          <button
            type="button"
            data-focusable="true"
            className={`tv-chip ${selectedTab === "tv" ? "tv-chip--active" : ""}`}
            style={{ marginBottom: 0 }}
            onClick={() => setSelectedTab("tv")}
            {...pointer}
          >
            <span>TV Shows</span>
            {loaded ? (
              <span className="tabular-nums" style={{ marginLeft: 10, opacity: 0.78 }}>
                {series.length}
              </span>
            ) : null}
          </button>
        </div>

        {loaded ? (
          <div
            className="tabular-nums"
            style={{ fontSize: 23, color: "var(--color-muted-foreground)", fontWeight: 600 }}
          >
            {visibleCards.length} {countNoun}
          </div>
        ) : null}
      </header>

      <div className="tv-chip-row" aria-label="Filters and sort">
        {filterOptions.map((filter) => {
          const active = selectedFilter === filter.id;
          return (
            <button
              key={filter.id}
              type="button"
              data-focusable="true"
              className={`tv-chip ${active ? "tv-chip--active" : ""}`}
              onClick={() => setSelectedFilter(filter.id)}
              {...pointer}
            >
              <span>{filter.label}</span>
              {loaded ? (
                <span className="tabular-nums" style={{ marginLeft: 10, opacity: 0.78 }}>
                  {filterCounts[filter.id]}
                </span>
              ) : null}
            </button>
          );
        })}

        <button
          type="button"
          data-focusable="true"
          className="tv-chip"
          onClick={cycleSort}
          {...pointer}
        >
          Sort: {SORT_LABELS[selectedSort]}
        </button>
      </div>

      {loading && !loaded ? (
        <TvStatePanel
          tone="loading"
          title="Loading library…"
          message="Fetching your movies and TV shows."
        />
      ) : error && !loaded ? (
        <TvStatePanel
          tone="error"
          title="Could not load library"
          message={error}
          actionLabel="Retry"
          onAction={() => {
            void loadLibrary(false);
          }}
        />
      ) : visibleCards.length === 0 ? (
        allTabCards.length === 0 ? (
          <TvStatePanel
            tone="neutral"
            title={selectedTab === "movies" ? "No movies in library" : "No TV shows in library"}
            message="Titles in your Constellarr library will appear here."
          />
        ) : (
          <TvStatePanel
            tone="neutral"
            title="No matching titles"
            message={`No ${selectedTab === "movies" ? "movies" : "TV shows"} match the "${activeFilterLabel}" filter.`}
            actionLabel="Show all"
            onAction={() => setSelectedFilter("all")}
          />
        )
      ) : (
        <div>
          {error ? (
            <div
              role="alert"
              className="tv-panel"
              style={{
                borderColor: "rgba(255, 69, 58, 0.45)",
                padding: "20px 28px",
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
              }}
            >
              <div style={{ marginRight: 24 }}>
                <div style={{ fontSize: 23, fontWeight: 700, color: "var(--color-destructive)" }}>
                  Could not refresh library
                </div>
                <div style={{ marginTop: 4, fontSize: 21, color: "var(--color-muted-foreground)" }}>
                  {error}
                </div>
              </div>
              <TvButton
                label="Retry"
                variant="secondary"
                onClick={() => {
                  void loadLibrary(false);
                }}
              />
            </div>
          ) : null}

          <div className="tv-poster-grid">
            {visibleCards.map((card) => {
              const subtitle =
                card.year > 0
                  ? String(card.year)
                  : card.kind === "movies"
                    ? "Movie"
                    : "TV Series";
              return (
                <TvPosterCard
                  key={`${card.kind}:${card.id}`}
                  title={card.title}
                  subtitle={subtitle}
                  serverUrl={serverUrl}
                  token={token}
                  posterUrl={card.poster}
                  status={card.status}
                  progress={card.progress}
                  badge={card.rating != null ? card.rating.toFixed(1) : null}
                  onClick={() => {
                    if (card.kind === "movies") onOpenMovie(card.id);
                    else onOpenSeries(card.id);
                  }}
                />
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}
