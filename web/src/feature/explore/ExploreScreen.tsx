import { useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  DiscoveryApi,
  libraryShortcut,
  isAbortError,
  Permissions,
  type ExploreCard,
  type ExploreResponse,
  type ExploreRow,
  type Tailored,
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

const EXPLORE_TOPICS = new Set(["movies", "tv", "requests", "recommendations"]);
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

function curateRows(rows: ExploreRow[], tailored: Tailored | null): ExploreRow[] {
  const week = rows.find(row => row.id === "trending-week")?.cards ?? [];
  const day = rows.find(row => row.id === "trending-day");
  const picks: ExploreCard[] = [];
  if (tailored?.aiConfigured) {
    for (const item of tailored.recommendation?.candidates ?? []) {
      if (!item.verified || item.accepted || item.dismissed || !item.tmdbId ||
          !["movie", "tv"].includes(item.mediaType)) continue;
      if (picks.some(p => p.mediaType === item.mediaType && p.tmdbId === item.tmdbId)) continue;
      picks.push({ ...item, tmdbId: item.tmdbId, overview: item.reason,
        rating: item.rating ?? 0, backdrop: item.backdrop ?? "" });
    }
  }
  const featured = new Set(pickFeaturedCards(rows).map(cardKey));
  const gems = distinctCards(rows)
    .filter(card => card.rating >= 7.5 && !card.libraryId && !featured.has(cardKey(card)))
    .sort((a, b) => b.rating - a.rating).slice(0, 16);
  return [
    { id: "trending-week", title: "Top 10 this week", cards: week.slice(0, 10) },
    { id: "for-you", title: "Picked for you", cards: picks },
    ...(day ? [day] : []),
    { id: "gems", title: "Hidden gems", cards: gems },
    ...rows.filter(row => !["trending-day", "trending-week"].includes(row.id)).map(row => {
      if (row.id === "popular-movies") return { ...row, title: "Featured movies" };
      if (row.id === "popular-tv") return { ...row, title: "Featured series" };
      return row;
    }),
  ].filter(row => row.cards.length > 0);
}

function cardKey(card: ExploreCard) {
  return card.mediaType + "-" + card.tmdbId;
}

function distinctCards(rows: ExploreRow[]) {
  const cards = new Map<string, ExploreCard>();
  for (const row of rows) {
    for (const card of row.cards) if (!cards.has(cardKey(card))) cards.set(cardKey(card), card);
  }
  return Array.from(cards.values());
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
      if (card.backdrop?.trim().length > 0) {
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

export interface ExplorePosition {
  filter: ExploreKindFilter;
  genre: string;
  query: string;
  heroIndex: number;
  posterKey?: string;
}

export function ExploreScreen(props: {
  position: { current: ExplorePosition | null };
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
  const canWriteRequests = hasPermission(signedIn, Permissions.REQUESTS_WRITE);
  const canPersonalize = hasPermission(signedIn, Permissions.LIBRARY_READ);
  const canReadRequests =
    signedIn.user === null ||
    hasPermission(signedIn, Permissions.REQUESTS_READ) ||
    session.can(Permissions.REQUESTS_READ);

  const [saved] = useState(() => props.position.current);
  const region = useMemo(() => DiscoveryApi.deviceRegion(), []);
  const [data, setData] = useState<ExploreResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadTick, setReloadTick] = useState(0);
  const [filter, setFilter] = useState<ExploreKindFilter>(saved?.filter ?? "all");
  const [heroIndex, setHeroIndex] = useState(saved?.heroIndex ?? 0);
  const [sseConnected, setSseConnected] = useState(session.sseConnected);
  const hasDataRef = useRef(false);
  const [genre, setGenre] = useState(saved?.genre ?? "");
  const [query, setQuery] = useState(saved?.query ?? "");
  const term = query.trim();
  const [results, setResults] = useState<ExploreCard[] | null>(null);
  const [searchError, setSearchError] = useState("");
  const [tailored, setTailored] = useState<Tailored | null>(null);
  const pointer = usePointerFocusHandlers();

  useEffect(() => {
    setResults(null);
    setSearchError("");
    if (!allowed || !term) return;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      void DiscoveryApi.search(signedIn.api, term, controller.signal).then(cards => {
        if (!controller.signal.aborted) setResults(cards);
      }, err => {
        if (!controller.signal.aborted) setSearchError(describeError(err));
      });
    }, 350);
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [allowed, signedIn.api, term]);

  useEffect(() => {
    if (!allowed || !canPersonalize) {
      setTailored(null);
      return;
    }
    const controller = new AbortController();
    let timer: number | undefined;
    async function refresh(attempt = 0) {
      try {
        const response = await DiscoveryApi.tailored(signedIn.api, controller.signal);
        if (controller.signal.aborted) return;
        setTailored(response);
        if (response.refreshing && attempt < 19) {
          timer = window.setTimeout(() => void refresh(attempt + 1), 5000);
        }
      } catch {
        if (!controller.signal.aborted) setTailored(null);
      }
    }
    void refresh();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [allowed, canPersonalize, signedIn.api, reloadTick]);

  useEffect(() => {
    hasDataRef.current = false;
    setData(null);
    setTailored(null);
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

  const openCard = (card: ExploreCard, posterKey?: string) => {
    props.position.current = { filter, genre, query, heroIndex, posterKey };
    const libraryId = libraryShortcut(card, canWriteRequests);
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

  const allRows = useMemo(() => term
    ? [{ id: "search", title: "Search results", cards: results ?? [] }]
    : data?.rows ?? [], [data, term, results]);
  const cards = useMemo(() => distinctCards(allRows), [allRows]);
  const genres = useMemo(() => {
    const names = new Set<string>();
    for (const card of cards) for (const name of card.genres ?? []) if (name) names.add(name);
    return Array.from(names).sort();
  }, [cards]);
  const browsing = !term && filter === "all" && !genre;
  const filteredRows = useMemo(() => {
    if (browsing) return curateRows(allRows, tailored);
    const matches = cards.filter(card => (filter === "all" || card.mediaType === filter)
      && (!genre || card.genres?.includes(genre)));
    return matches.length ? [{ id: "filtered", title: term ? "Search results" : genre || "Matches", cards: matches }] : [];
  }, [allRows, browsing, cards, filter, genre, tailored, term]);
  const featured = useMemo(() => browsing ? pickFeaturedCards(allRows) : [], [allRows, browsing]);
  const safeHeroIndex = featured.length > 0 ? heroIndex % featured.length : 0;
  const activeHero = featured[safeHeroIndex] ?? null;

  const restored = useRef(false);
  useEffect(() => {
    if (restored.current || !saved?.posterKey || !data || (term && !results)) return;
    const target = Array.from(document.querySelectorAll<HTMLElement>("[data-explore-key]"))
      .find(node => node.dataset.exploreKey === saved.posterKey);
    if (!target) return;
    restored.current = true;
    target.focus();
  }, [saved, data, term, results, filteredRows]);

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
            label: libraryShortcut(activeHero, canWriteRequests) ? "Open in library" : "View title",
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

      <div className="tv-chip-row">
        <input type="search" className="tv-input" style={{ maxWidth: 480 }} aria-label="Search Explore" placeholder="Search Explore"
          data-focusable="true" value={query} {...pointer}
          onChange={event => { setQuery(event.target.value); setGenre(""); }} />
      </div>
      {(genres.length > 0 || genre) && <div className="tv-chip-row">
        {["", ...genres].map(name => (
          <FilterChip key={name} label={name || "All genres"} active={genre === name} onClick={() => setGenre(name)} />
        ))}
      </div>}
      {term && results === null ? (
        <TvStatePanel tone={searchError ? "error" : "loading"} title={searchError || "Searching…"} />
      ) : allRows.length === 0 && filteredRows.length === 0 ? (
        <TvStatePanel
          title="Nothing to explore yet"
          message="TMDB lists appear here once the server has loaded them."
        />
      ) : filteredRows.length === 0 ? (
        <TvStatePanel
          title="No matching titles"
          message="Try another title or clear your filters."
          actionLabel="Show all"
          onAction={() => {
            setFilter("all");
            setQuery("");
            setGenre("");
            setHeroIndex(0);
          }}
        />
      ) : (
        filteredRows.map((row, rowIndex) => {
          const ranked = row.id === "trending-week";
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
                    exploreKey={row.id + "/" + cardKey(card)}
                    title={card.title}
                    subtitle={row.id === "for-you" ? card.overview : subtitleParts.join(" · ")}
                    serverUrl={serverUrl}
                    token={token}
                    posterUrl={card.poster}
                    status={exploreCardStatus(card)}
                    progress={card.libraryStatus === "downloading" ? card.progress : null}
                    badge={badge}
                    defaultFocus={!activeHero && rowIndex === 0 && cardIndex === 0}
                    onClick={() => openCard(card, row.id + "/" + cardKey(card))}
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
