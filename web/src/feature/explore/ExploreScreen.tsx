import { useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  DiscoveryApi,
  isAbortError,
  Permissions,
  type ExploreCard,
  type ExploreResponse,
  type ExploreRow,
  type ServerEvent,
  type StatusModel,
} from "../../api";
import type { SessionManager, SessionState } from "../../session";
import { usePointerFocusHandlers } from "../../ui/focus";
import {
  TvButton,
  TvHeroBanner,
  TvMediaRail,
  TvPosterCard,
  TvStatePanel,
} from "../../ui/TvPrimitives";

type SignedInSession = Extract<SessionState, { status: "signedIn" }>;
type ExploreKindFilter = "all" | "movie" | "tv";

const KIND_FILTERS: ReadonlyArray<{ id: ExploreKindFilter; label: string }> = [
  { id: "all", label: "All" },
  { id: "movie", label: "Movies" },
  { id: "tv", label: "TV Series" },
];

const EXPLORE_TOPICS = new Set(["movies", "tv", "requests"]);
const POLL_INTERVAL_MS = 30_000;

function hasPermission(signedIn: SignedInSession, permission: string): boolean {
  return signedIn.user?.permissions.includes(permission) === true;
}

function canAccessExplore(signedIn: SignedInSession): boolean {
  if (signedIn.user === null) return true;
  return (
    hasPermission(signedIn, Permissions.LIBRARY_READ) ||
    hasPermission(signedIn, Permissions.REQUESTS_WRITE) ||
    hasPermission(signedIn, Permissions.REQUESTS_READ)
  );
}

function shouldRefreshExplore(event: ServerEvent): boolean {
  return (
    event.type === "resync" ||
    (event.type === "topicChanged" && EXPLORE_TOPICS.has(event.topic))
  );
}

function describeError(error: unknown): string {
  if (error instanceof ApiError && error.message.trim().length > 0) {
    return error.message;
  }
  if (error instanceof Error && error.message.trim().length > 0) {
    return error.message;
  }
  return "Something went wrong.";
}

function notSetUpReason(error: unknown): string | null {
  if (error instanceof ApiError && error.status === 503) {
    return error.message.trim() || "TMDB discovery is not configured on this server.";
  }
  return null;
}

function exploreCardStatus(card: ExploreCard): StatusModel | null {
  const libraryStatus = card.libraryStatus?.trim() ?? "";
  if (libraryStatus.length > 0) {
    switch (libraryStatus) {
      case "available":
        return { label: "Downloaded", tone: "neutral" };
      case "cutoff-unmet":
        return { label: "Upgrade wanted", tone: "info" };
      case "downloading":
      case "queued": {
        const pct = card.progress;
        const label =
          pct != null && Number.isFinite(pct)
            ? `Downloading ${Math.floor(Math.max(0, Math.min(100, pct)))}%`
            : "Downloading";
        return { label, tone: "signal", live: true };
      }
      case "importing":
        return { label: "Importing", tone: "signal", live: true };
      case "paused":
        return { label: "Paused", tone: "neutral" };
      case "failed":
      case "import-failed":
        return { label: "Failed", tone: "destructive" };
      case "unmonitored":
        return { label: "Unmonitored", tone: "faint" };
      default:
        return { label: "Missing", tone: "signal" };
    }
  }
  if (card.requestStatus === "approving" || card.requestStatus === "approved") {
    return { label: "Approved", tone: "info" };
  }
  if (card.requestStatus === "pending") {
    return { label: "Requested", tone: "neutral" };
  }
  return null;
}

function filterRows(rows: ExploreRow[], filter: ExploreKindFilter): ExploreRow[] {
  if (filter === "all") {
    return rows.filter((row) => row.cards.length > 0);
  }
  const out: ExploreRow[] = [];
  for (const row of rows) {
    const cards = row.cards.filter((card) => card.mediaType === filter);
    if (cards.length > 0) {
      out.push({ ...row, cards });
    }
  }
  return out;
}

function pickFeaturedCards(rows: ExploreRow[], maxCount = 5): ExploreCard[] {
  const seen = new Set<string>();
  const withBackdrop: ExploreCard[] = [];
  const rest: ExploreCard[] = [];
  for (const row of rows) {
    for (const card of row.cards) {
      const key = `${card.mediaType}-${card.tmdbId}`;
      if (seen.has(key)) continue;
      seen.add(key);
      if (card.backdrop.trim().length > 0) {
        withBackdrop.push(card);
        if (withBackdrop.length >= maxCount) return withBackdrop;
      } else {
        rest.push(card);
      }
    }
  }
  return [...withBackdrop, ...rest].slice(0, maxCount);
}

function FilterChip({
  label,
  active,
  onClick,
}: {
  label: string;
  active: boolean;
  onClick: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  return (
    <button
      type="button"
      data-focusable="true"
      onClick={onClick}
      className={`tv-chip ${active ? "tv-chip--active" : ""}`}
      {...pointer}
    >
      {label}
    </button>
  );
}

export function ExploreScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onOpenExploreTitle: (mediaType: string, tmdbId: number) => void;
  onOpenRequests: () => void;
}): JSX.Element {
  const { signedIn, session, onOpenMovie, onOpenSeries, onOpenExploreTitle, onOpenRequests } =
    props;

  const allowed = canAccessExplore(signedIn);
  const canReadRequests =
    signedIn.user === null ||
    hasPermission(signedIn, Permissions.REQUESTS_READ) ||
    session.can(Permissions.REQUESTS_READ);

  const region = useMemo(() => DiscoveryApi.deviceRegion(), []);
  const [data, setData] = useState<ExploreResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadTick, setReloadTick] = useState(0);
  const [filter, setFilter] = useState<ExploreKindFilter>("all");
  const [heroIndex, setHeroIndex] = useState(0);
  const [sseConnected, setSseConnected] = useState(session.sseConnected);
  const hasDataRef = useRef(false);

  useEffect(() => {
    hasDataRef.current = false;
    setData(null);
    setError(null);
    setLoading(true);
  }, [signedIn.connection.serverUrl, signedIn.connection.token]);

  useEffect(() => {
    if (!allowed) {
      setLoading(false);
      return;
    }

    const controller = new AbortController();
    let active = true;

    if (!hasDataRef.current) {
      setLoading(true);
    }

    void DiscoveryApi.getExplore(signedIn.api, region, controller.signal)
      .then((res) => {
        if (!active) return;
        hasDataRef.current = true;
        setData(res);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active || isAbortError(err)) return;
        if (!hasDataRef.current) {
          setError(err);
        }
      })
      .finally(() => {
        if (!active) return;
        setLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [allowed, region, reloadTick, signedIn.api]);

  useEffect(() => {
    const unsubSse = session.subscribeSse(setSseConnected);
    setSseConnected(session.sseConnected);
    const unsubEvents = session.subscribeEvents((event) => {
      if (shouldRefreshExplore(event)) {
        setReloadTick((tick) => tick + 1);
      }
    });
    return () => {
      unsubSse();
      unsubEvents();
    };
  }, [session]);

  useEffect(() => {
    if (!allowed || sseConnected) return;
    const id = window.setInterval(() => {
      setReloadTick((tick) => tick + 1);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(id);
  }, [allowed, sseConnected]);

  const openCard = (card: ExploreCard) => {
    const libraryId = card.libraryId?.trim();
    if (libraryId) {
      if (card.mediaType === "movie") {
        onOpenMovie(libraryId);
      } else {
        onOpenSeries(libraryId);
      }
    } else {
      onOpenExploreTitle(card.mediaType, card.tmdbId);
    }
  };

  const allRows = useMemo(() => data?.rows ?? [], [data]);
  const filteredRows = useMemo(() => filterRows(allRows, filter), [allRows, filter]);
  const featured = useMemo(() => pickFeaturedCards(filteredRows, 5), [filteredRows]);
  const safeHeroIndex = featured.length > 0 ? heroIndex % featured.length : 0;
  const activeHero = featured[safeHeroIndex] ?? null;

  const isForbidden =
    !allowed || (data === null && error instanceof ApiError && error.kind === "Forbidden");

  if (isForbidden) {
    return (
      <div>
        <div className="tv-page-header">
          <h1 className="tv-page-title">Explore</h1>
        </div>
        <TvStatePanel
          title="Explore is not available for this account"
          message="Your account needs library or request permissions to browse Explore."
        />
      </div>
    );
  }

  if (loading && data === null) {
    return (
      <div>
        <div className="tv-page-header">
          <h1 className="tv-page-title">Explore</h1>
        </div>
        <TvStatePanel
          tone="loading"
          title="Loading Explore…"
          message="Fetching trending movies and TV series."
        />
      </div>
    );
  }

  const setupReason = data === null ? notSetUpReason(error) : null;
  if (setupReason !== null) {
    return (
      <div>
        <div className="tv-page-header">
          <h1 className="tv-page-title">Explore</h1>
          {canReadRequests ? (
            <TvButton label="Requests" variant="secondary" defaultFocus onClick={onOpenRequests} />
          ) : null}
        </div>
        <TvStatePanel title="Explore is not set up yet" message={setupReason} />
      </div>
    );
  }

  if (error !== null && data === null) {
    return (
      <div>
        <div className="tv-page-header">
          <h1 className="tv-page-title">Explore</h1>
          {canReadRequests ? (
            <TvButton label="Requests" variant="secondary" onClick={onOpenRequests} />
          ) : null}
        </div>
        <TvStatePanel
          tone="error"
          title="Could not load Explore"
          message={describeError(error)}
          actionLabel="Try again"
          onAction={() => {
            setError(null);
            setLoading(true);
            setReloadTick((tick) => tick + 1);
          }}
        />
      </div>
    );
  }

  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const showRequestsButton =
    canReadRequests ||
    Boolean(data?.permissions.requestsWrite) ||
    Boolean(data?.permissions.approve);

  const heroMeta = activeHero
    ? [
        activeHero.year && activeHero.year > 0 ? String(activeHero.year) : null,
        activeHero.mediaType === "movie" ? "Movie" : "Series",
        activeHero.rating > 0 ? `★ ${activeHero.rating.toFixed(1)}` : null,
      ]
        .filter((part): part is string => Boolean(part))
        .join(" · ")
    : null;

  return (
    <div>
      <div className="tv-page-header">
        <div>
          <h1 className="tv-page-title">Explore</h1>
          {data?.region ? (
            <p className="tv-page-subtitle">Trending movies and TV series · {data.region}</p>
          ) : null}
        </div>
        {showRequestsButton ? (
          <TvButton label="Requests" variant="secondary" onClick={onOpenRequests} />
        ) : null}
      </div>

      {activeHero ? (
        <TvHeroBanner
          eyebrow={`#${safeHeroIndex + 1} Trending`}
          title={activeHero.title}
          subtitle={heroMeta}
          overview={activeHero.overview || null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={activeHero.backdrop || activeHero.poster}
          primaryAction={{
            label: activeHero.libraryId?.trim() ? "Open in library" : "View title",
            defaultFocus: true,
            onClick: () => openCard(activeHero),
          }}
          secondaryAction={
            featured.length > 1
              ? {
                  label: `Next spotlight (${safeHeroIndex + 1}/${featured.length})`,
                  onClick: () => setHeroIndex((prev) => (prev + 1) % featured.length),
                }
              : undefined
          }
        />
      ) : null}

      <div className="tv-chip-row">
        {KIND_FILTERS.map((item) => (
          <FilterChip
            key={item.id}
            label={item.label}
            active={filter === item.id}
            onClick={() => {
              setFilter(item.id);
              setHeroIndex(0);
            }}
          />
        ))}
      </div>

      {allRows.length === 0 ? (
        <TvStatePanel
          title="Nothing to explore yet"
          message="TMDB lists appear here once the server has loaded them."
        />
      ) : filteredRows.length === 0 ? (
        <TvStatePanel
          title={`No ${filter === "movie" ? "movies" : "series"} in these lists`}
          message="Switch back to All to see every trending list."
          actionLabel="Show all"
          onAction={() => {
            setFilter("all");
            setHeroIndex(0);
          }}
        />
      ) : (
        filteredRows.map((row, rowIndex) => {
          const ranked = rowIndex === 0;
          const cards = ranked ? row.cards.slice(0, 10) : row.cards;
          return (
            <TvMediaRail key={row.id} title={row.title}>
              {cards.map((card, cardIndex) => {
                const subtitleParts = [
                  card.year && card.year > 0
                    ? String(card.year)
                    : card.mediaType === "movie"
                      ? "Movie"
                      : "Series",
                  card.rating > 0 ? `★ ${card.rating.toFixed(1)}` : null,
                ].filter((part): part is string => Boolean(part));
                const badge = ranked ? `#${cardIndex + 1}` : null;
                return (
                  <TvPosterCard
                    key={`${row.id}-${card.mediaType}-${card.tmdbId}`}
                    title={card.title}
                    subtitle={subtitleParts.join(" · ")}
                    serverUrl={serverUrl}
                    token={token}
                    posterUrl={card.poster}
                    status={exploreCardStatus(card)}
                    progress={card.libraryStatus === "downloading" ? card.progress : null}
                    badge={badge}
                    defaultFocus={!activeHero && rowIndex === 0 && cardIndex === 0}
                    onClick={() => openCard(card)}
                  />
                );
              })}
            </TvMediaRail>
          );
        })
      )}
    </div>
  );
}
