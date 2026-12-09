import { useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  DiscoveryApi,
  formatRelativeOrDate,
  isAbortError,
  Permissions,
  RequestsApi,
  type AddChoice,
  type AddOptions,
  type ExploreCard,
  type ExploreRow,
  type MediaRequest,
  type PlaybackTarget,
  type ServerEvent,
  type StatusModel,
  type TitlePerson,
  type TitleView,
} from "../../api";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler, usePointerFocusHandlers } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvConfirmDialog,
  TvMediaRail,
  TvPosterCard,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

type SignedInSession = Extract<SessionState, { status: "signedIn" }>;
type TitleAction = "library" | "add" | "request" | "requested" | "none";

type PendingConfirm =
  | { kind: "add"; choice: AddChoice; confirmLabel: string }
  | { kind: "request" };

const EXPLORE_TOPICS = new Set(["movies", "tv", "requests"]);
const POLL_INTERVAL_MS = 30_000;

const MONITOR_LABELS: Record<string, string> = {
  all: "every episode",
  future: "episodes that air from now on",
  none: "no episodes",
  missing: "episodes without a file",
  existing: "episodes that already have a file",
  first: "the first season",
  latest: "the latest season",
};

const SERIES_MONITOR_OPTIONS: ReadonlyArray<{ value: string; label: string }> = [
  { value: "all", label: "All episodes" },
  { value: "future", label: "Future episodes" },
  { value: "missing", label: "Missing episodes" },
  { value: "first", label: "First season" },
  { value: "latest", label: "Latest season" },
  { value: "none", label: "Not monitored" },
];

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

function defaultAddChoice(mediaType: string): AddChoice {
  if (mediaType === "movie") {
    return { kind: "movie", profileId: "", rootId: "", monitored: true, search: true };
  }
  return { kind: "tv", profileId: "", rootId: "", monitor: "all", search: true };
}

function describeAdd(title: string, choice: AddChoice, options: AddOptions | null): string {
  const profileName = options?.profiles.find((p) => p.id === (choice.profileId ?? ""))?.name;
  const rootPath = options?.roots.find((r) => r.id === (choice.rootId ?? ""))?.path;
  const placeParts: string[] = [];
  if (profileName && profileName.trim().length > 0) placeParts.push(`${profileName} quality`);
  if (rootPath && rootPath.trim().length > 0) placeParts.push(`in ${rootPath}`);
  const place = placeParts.join(", ");
  const added =
    place.length > 0
      ? `${title} will be added to the library with ${place}`
      : `${title} will be added to the library`;

  if (choice.kind === "movie") {
    if (choice.search) {
      return `${added}. Constellarr will search for it and download the best release.`;
    }
    if (choice.monitored) {
      return `${added} and wait in Wanted until you choose a release.`;
    }
    return `${added}, not monitored. Nothing is downloaded.`;
  }

  if ((choice.monitor ?? "all") === "none") {
    return `${added}, not monitored. Nothing is downloaded.`;
  }
  const scope = MONITOR_LABELS[choice.monitor ?? "all"] ?? "monitored episodes";
  return `${added}. Constellarr will search for ${scope} and download them.`;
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

function resolveTitleAction(
  card: ExploreCard,
  canWriteLibrary: boolean,
  canWriteRequests: boolean,
): TitleAction {
  if (card.libraryId && card.libraryId.trim().length > 0) return "library";
  if (canWriteLibrary) return "add";
  if (card.requestId && card.requestId.trim().length > 0) return "requested";
  if (canWriteRequests) return "request";
  return "none";
}

function resolveUserRequestBanner(req: MediaRequest): { label: string; detail: string } {
  const created = formatRelativeOrDate(req.createdAt);
  switch (req.status) {
    case "pending":
      return {
        label: "Waiting for review",
        detail:
          req.delivery.phase === "failed" && req.delivery.message
            ? `Last approval failed: ${req.delivery.message}`
            : `Requested ${created}`,
      };
    case "approving":
      return {
        label: req.delivery.message ? "Approval failed" : "Approving",
        detail: req.delivery.message
          ? `${req.delivery.message}. Retrying automatically.`
          : `Requested ${created}`,
      };
    case "rejected":
      return {
        label: "Declined",
        detail: req.decisionNote.trim() || `Requested ${created}`,
      };
    case "cancelled":
      return { label: "Cancelled", detail: `Requested ${created}` };
    default:
      if (req.delivery.available || req.delivery.phase === "available" || req.status === "available") {
        return { label: "Available", detail: `Requested ${created}` };
      }
      return {
        label: "Approved",
        detail: req.delivery.message?.trim() || `Requested ${created}`,
      };
  }
}

function OptionChip({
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

function PersonTile({
  person,
  serverUrl,
  token,
}: {
  person: TitlePerson;
  serverUrl: string;
  token: string;
}) {
  return (
    <div
      style={{
        width: 190,
        flexShrink: 0,
        marginRight: 24,
        textAlign: "center",
      }}
    >
      <div
        style={{
          width: 140,
          height: 140,
          borderRadius: 9999,
          overflow: "hidden",
          margin: "0 auto 12px",
          border: "1px solid var(--color-border-strong)",
          background: "var(--color-raised)",
        }}
      >
        <TvImage
          serverUrl={serverUrl}
          token={token}
          src={person.photo}
          alt={person.name}
          pixelWidth={180}
          style={{ width: "100%", height: "100%", objectFit: "cover" }}
        />
      </div>
      <div
        style={{
          fontSize: 22,
          fontWeight: 600,
          whiteSpace: "nowrap",
          overflow: "hidden",
          textOverflow: "ellipsis",
        }}
      >
        {person.name}
      </div>
      {person.role.trim().length > 0 ? (
        <div
          style={{
            marginTop: 4,
            fontSize: 19,
            color: "var(--color-faint-foreground)",
            whiteSpace: "nowrap",
            overflow: "hidden",
            textOverflow: "ellipsis",
          }}
        >
          {person.role}
        </div>
      ) : null}
    </div>
  );
}

export function ExploreTitleScreen(props: {
  mediaType: string;
  tmdbId: number;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onPlay: (target: PlaybackTarget) => void;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onOpenExploreTitle: (mediaType: string, tmdbId: number) => void;
  onBack: () => void;
}): JSX.Element {
  const {
    mediaType,
    tmdbId,
    signedIn,
    session,
    onPlay,
    onOpenMovie,
    onOpenSeries,
    onOpenExploreTitle,
    onBack,
  } = props;

  const normalizedType = mediaType === "tv" ? "tv" : "movie";
  const allowed = canAccessExplore(signedIn);

  useBackHandler(() => {
    onBack();
    return true;
  }, true);

  const [titleView, setTitleView] = useState<TitleView | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadTick, setReloadTick] = useState(0);
  const hasTitleRef = useRef(false);

  const [relatedRows, setRelatedRows] = useState<ExploreRow[] | null>(null);
  const [relatedLoading, setRelatedLoading] = useState(true);
  const [relatedError, setRelatedError] = useState<string | null>(null);
  const [relatedTick, setRelatedTick] = useState(0);
  const hasRelatedRef = useRef(false);

  const [userRequest, setUserRequest] = useState<MediaRequest | null>(null);
  const [addOptions, setAddOptions] = useState<AddOptions | null>(null);
  const [addChoice, setAddChoice] = useState<AddChoice>(() => defaultAddChoice(normalizedType));
  const [showAddOptions, setShowAddOptions] = useState(false);

  const [pendingConfirm, setPendingConfirm] = useState<PendingConfirm | null>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [sseConnected, setSseConnected] = useState(session.sseConnected);

  useEffect(() => {
    hasTitleRef.current = false;
    hasRelatedRef.current = false;
    setTitleView(null);
    setError(null);
    setLoading(true);
    setRelatedRows(null);
    setRelatedError(null);
    setRelatedLoading(true);
    setUserRequest(null);
    setAddChoice(defaultAddChoice(normalizedType));
    setShowAddOptions(false);
    setPendingConfirm(null);
    setActionError(null);
  }, [normalizedType, tmdbId, signedIn.connection.serverUrl, signedIn.connection.token]);

  useEffect(() => {
    if (!allowed) {
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    let active = true;
    if (!hasTitleRef.current) setLoading(true);

    void DiscoveryApi.getTitleByTmdb(signedIn.api, normalizedType, tmdbId, controller.signal)
      .then((view) => {
        if (!active) return;
        hasTitleRef.current = true;
        setTitleView(view);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active || isAbortError(err)) return;
        if (!hasTitleRef.current) setError(err);
      })
      .finally(() => {
        if (!active) return;
        setLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [allowed, normalizedType, reloadTick, signedIn.api, tmdbId]);

  useEffect(() => {
    if (!allowed) {
      setRelatedLoading(false);
      return;
    }
    const controller = new AbortController();
    let active = true;
    if (!hasRelatedRef.current) setRelatedLoading(true);
    setRelatedError(null);

    void DiscoveryApi.getTitleRows(signedIn.api, normalizedType, tmdbId, controller.signal)
      .then((rows) => {
        if (!active) return;
        hasRelatedRef.current = true;
        setRelatedRows(rows);
      })
      .catch((err: unknown) => {
        if (!active || isAbortError(err)) return;
        setRelatedError(describeError(err));
      })
      .finally(() => {
        if (!active) return;
        setRelatedLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [allowed, normalizedType, relatedTick, signedIn.api, tmdbId]);

  const canReadRequests =
    hasPermission(signedIn, Permissions.REQUESTS_READ) || session.can(Permissions.REQUESTS_READ);
  const canWriteLibrary =
    Boolean(titleView?.permissions.libraryWrite) ||
    hasPermission(signedIn, Permissions.LIBRARY_WRITE) ||
    session.can(Permissions.LIBRARY_WRITE);
  const canWriteRequests =
    Boolean(titleView?.permissions.requestsWrite) ||
    hasPermission(signedIn, Permissions.REQUESTS_WRITE) ||
    session.can(Permissions.REQUESTS_WRITE);

  const loadedImdbId = titleView?.card.imdbId?.trim() ?? "";
  const loadedMediaType = titleView?.card.mediaType ?? normalizedType;
  const userId = signedIn.user?.id ?? null;

  useEffect(() => {
    if (!canReadRequests || !loadedImdbId || !userId) {
      setUserRequest(null);
      return;
    }
    const controller = new AbortController();
    let active = true;
    void RequestsApi.listRequests(
      signedIn.api,
      { type: loadedMediaType, q: loadedImdbId },
      controller.signal,
    )
      .then((res) => {
        if (!active) return;
        setUserRequest(
          RequestsApi.latestRequestFor(res.requests, userId, loadedMediaType, loadedImdbId),
        );
      })
      .catch(() => {
        // Non-blocking secondary info.
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [canReadRequests, loadedImdbId, loadedMediaType, reloadTick, signedIn.api, userId]);

  useEffect(() => {
    if (!canWriteLibrary) {
      setAddOptions(null);
      return;
    }
    const controller = new AbortController();
    let active = true;
    void DiscoveryApi.getAddOptions(signedIn.api.withoutAuthCallback(), normalizedType, controller.signal)
      .then((opts) => {
        if (!active) return;
        setAddOptions(opts);
      })
      .catch(() => {
        if (!active) return;
        setAddOptions({ profiles: [], roots: [] });
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [canWriteLibrary, normalizedType, signedIn.api]);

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

  const nonEmptyRelated = useMemo(
    () => (relatedRows ?? []).filter((row) => row.cards.length > 0),
    [relatedRows],
  );

  const openRelatedCard = (relCard: ExploreCard) => {
    const libId = relCard.libraryId?.trim();
    if (libId) {
      if (relCard.mediaType === "movie") {
        onOpenMovie(libId);
      } else {
        onOpenSeries(libId);
      }
    } else {
      onOpenExploreTitle(relCard.mediaType, relCard.tmdbId);
    }
  };

  const isForbidden =
    !allowed || (titleView === null && error instanceof ApiError && error.kind === "Forbidden");

  if (isForbidden) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" defaultFocus onClick={onBack} />
        </div>
        <TvStatePanel
          title="Explore is not available for this account"
          message="Your account needs library or request permissions to view title details."
        />
      </div>
    );
  }

  if (loading && titleView === null) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" onClick={onBack} />
        </div>
        <TvStatePanel
          tone="loading"
          title="Loading title…"
          message="Fetching details from TMDB."
        />
      </div>
    );
  }

  const setupReason = titleView === null ? notSetUpReason(error) : null;
  if (setupReason !== null) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" defaultFocus onClick={onBack} />
        </div>
        <TvStatePanel title="Explore is not set up yet" message={setupReason} />
      </div>
    );
  }

  if (error !== null && titleView === null) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" onClick={onBack} />
        </div>
        <TvStatePanel
          tone="error"
          title="Could not load title"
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

  if (!titleView) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" defaultFocus onClick={onBack} />
        </div>
        <TvStatePanel title="Title not found" message="This title could not be loaded." />
      </div>
    );
  }

  const card = titleView.card;
  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const action = resolveTitleAction(card, canWriteLibrary, canWriteRequests);
  const status = exploreCardStatus(card);
  const libraryId = card.libraryId?.trim() ?? "";
  const imdbId = card.imdbId?.trim() ?? "";

  const metaParts = [
    card.year && card.year > 0 ? String(card.year) : null,
    card.mediaType === "movie" ? "Movie" : "TV Series",
    titleView.studio.trim() || null,
    card.rating > 0 ? `★ ${card.rating.toFixed(1)}` : null,
  ].filter((part): part is string => Boolean(part));

  const addWillSearch =
    addChoice.kind === "movie" || (addChoice.kind === "tv" && (addChoice.monitor ?? "all") !== "none");
  const addButtonLabel = addWillSearch ? "Add and search" : "Add";

  const handleConfirmSubmit = () => {
    if (actionBusy || !pendingConfirm) return;
    setActionBusy(true);
    setActionError(null);

    if (pendingConfirm.kind === "add") {
      if (!imdbId) {
        setActionBusy(false);
        setPendingConfirm(null);
        return;
      }
      const chosen = pendingConfirm.choice;
      void DiscoveryApi.addTitle(signedIn.api, card, imdbId, chosen)
        .then((id) => {
          setPendingConfirm(null);
          if (card.mediaType === "movie") {
            onOpenMovie(id);
          } else {
            onOpenSeries(id);
          }
        })
        .catch((err: unknown) => {
          setPendingConfirm(null);
          setActionError(describeError(err));
        })
        .finally(() => {
          setActionBusy(false);
        });
      return;
    }

    void DiscoveryApi.requestTitle(signedIn.api, card.mediaType, card.tmdbId)
      .then(() => {
        setPendingConfirm(null);
        setReloadTick((tick) => tick + 1);
      })
      .catch((err: unknown) => {
        setPendingConfirm(null);
        setActionError(describeError(err));
      })
      .finally(() => {
        setActionBusy(false);
      });
  };

  const confirmDialogProps = (() => {
    if (!pendingConfirm) return null;
    if (pendingConfirm.kind === "add") {
      return {
        title: `Add ${card.title}?`,
        message: describeAdd(card.title, pendingConfirm.choice, addOptions),
        confirmLabel: actionBusy ? "Adding…" : pendingConfirm.confirmLabel,
      };
    }
    const scopePhrase = card.mediaType === "tv" ? `${card.title}, every season,` : card.title;
    return {
      title: `Request ${card.title}?`,
      message: `An administrator will be asked to add ${scopePhrase} to the library. You can follow its progress in Requests.`,
      confirmLabel: actionBusy ? "Requesting…" : "Request",
    };
  })();

  const userRequestBanner = userRequest ? resolveUserRequestBanner(userRequest) : null;

  return (
    <div>
      <div className="tv-detail-top">
        <div className="tv-detail-poster">
          <TvImage
            serverUrl={serverUrl}
            token={token}
            src={card.poster}
            alt={card.title}
            pixelWidth={480}
            className="tv-poster-card__img"
          />
        </div>

        <div className="tv-detail-info">
          <div style={{ display: "flex", alignItems: "center", flexWrap: "wrap", marginBottom: 12 }}>
            <span
              style={{
                fontSize: 20,
                fontWeight: 700,
                letterSpacing: "0.08em",
                textTransform: "uppercase",
                color: "var(--color-signal)",
                marginRight: 16,
              }}
            >
              {card.mediaType === "movie" ? "Movie" : "TV Series"}
            </span>
            {status ? <TvStatusPill status={status} /> : null}
          </div>

          <h1 className="tv-hero__title">{card.title}</h1>

          {titleView.tagline.trim().length > 0 ? (
            <p
              style={{
                margin: "12px 0 0",
                fontSize: 26,
                color: "var(--color-foreground)",
                fontStyle: "italic",
              }}
            >
              {titleView.tagline}
            </p>
          ) : null}

          {metaParts.length > 0 ? (
            <div className="tv-detail-meta tabular-nums">
              <span>{metaParts.join(" · ")}</span>
            </div>
          ) : null}

          {card.overview.trim().length > 0 ? (
            <p className="tv-detail-plot">{card.overview}</p>
          ) : null}

          <div className="tv-detail-actions">
            {action === "library" && libraryId ? (
              card.mediaType === "movie" && card.libraryStatus === "available" ? (
                <>
                  <TvButton
                    label="Play"
                    variant="primary"
                    defaultFocus
                    onClick={() => onPlay({ kind: "movie", id: libraryId })}
                  />
                  <TvButton
                    label="Open in library"
                    variant="secondary"
                    onClick={() => onOpenMovie(libraryId)}
                  />
                </>
              ) : (
                <TvButton
                  label="Open in library"
                  variant="primary"
                  defaultFocus
                  onClick={() =>
                    card.mediaType === "movie" ? onOpenMovie(libraryId) : onOpenSeries(libraryId)
                  }
                />
              )
            ) : null}

            {action === "add" && imdbId ? (
              <>
                <TvButton
                  label={addButtonLabel}
                  variant="primary"
                  defaultFocus
                  disabled={actionBusy}
                  onClick={() => {
                    setActionError(null);
                    const submitted: AddChoice =
                      addChoice.kind === "movie"
                        ? { ...addChoice, search: true }
                        : { ...addChoice, search: (addChoice.monitor ?? "all") !== "none" };
                    setPendingConfirm({ kind: "add", choice: submitted, confirmLabel: addButtonLabel });
                  }}
                />
                <TvButton
                  label={showAddOptions ? "Hide add options" : "Add options"}
                  variant="secondary"
                  disabled={actionBusy}
                  onClick={() => setShowAddOptions((prev) => !prev)}
                />
              </>
            ) : null}

            {action === "request" ? (
              <TvButton
                label="Request title"
                variant="primary"
                defaultFocus
                disabled={actionBusy}
                onClick={() => {
                  setActionError(null);
                  setPendingConfirm({ kind: "request" });
                }}
              />
            ) : null}

            <TvButton
              label="Back"
              variant="secondary"
              defaultFocus={
                action === "requested" ||
                action === "none" ||
                (action === "add" && !imdbId)
              }
              disabled={actionBusy}
              onClick={onBack}
            />
          </div>
        </div>
      </div>

      {actionError ? (
        <div
          className="tv-panel"
          role="alert"
          style={{ borderColor: "rgba(255, 69, 58, 0.45)", padding: "24px 32px" }}
        >
          <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-destructive)" }}>
            Action failed
          </div>
          <div style={{ marginTop: 8, fontSize: 22, color: "var(--color-muted-foreground)" }}>
            {actionError}
          </div>
        </div>
      ) : null}

      {action === "add" && !imdbId ? (
        <div
          className="tv-panel"
          style={{ borderColor: "rgba(255, 159, 10, 0.45)", padding: "24px 32px" }}
        >
          <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-signal)" }}>
            No IMDb match
          </div>
          <div style={{ marginTop: 8, fontSize: 22, color: "var(--color-muted-foreground)" }}>
            TMDB has no IMDb ID for this title yet, so the library cannot add it.
          </div>
        </div>
      ) : null}

      {action === "add" && showAddOptions && imdbId ? (
        <div className="tv-panel">
          <h2 style={{ margin: "0 0 24px", fontSize: 30, fontWeight: 700 }}>Add options</h2>

          {addOptions && addOptions.profiles.length > 0 ? (
            <div style={{ marginBottom: 20 }}>
              <div className="tv-field__label">Quality profile</div>
              <div className="tv-chip-row" style={{ marginBottom: 0 }}>
                <OptionChip
                  label="Server default"
                  active={(addChoice.profileId ?? "") === ""}
                  onClick={() => setAddChoice({ ...addChoice, profileId: "" })}
                />
                {addOptions.profiles.map((profile) => (
                  <OptionChip
                    key={profile.id}
                    label={profile.name}
                    active={(addChoice.profileId ?? "") === profile.id}
                    onClick={() => setAddChoice({ ...addChoice, profileId: profile.id })}
                  />
                ))}
              </div>
            </div>
          ) : null}

          {addOptions && addOptions.roots.length > 0 ? (
            <div style={{ marginBottom: 20 }}>
              <div className="tv-field__label">Root folder</div>
              <div className="tv-chip-row" style={{ marginBottom: 0 }}>
                <OptionChip
                  label="Server default"
                  active={(addChoice.rootId ?? "") === ""}
                  onClick={() => setAddChoice({ ...addChoice, rootId: "" })}
                />
                {addOptions.roots.map((root) => (
                  <OptionChip
                    key={root.id}
                    label={root.path}
                    active={(addChoice.rootId ?? "") === root.id}
                    onClick={() => setAddChoice({ ...addChoice, rootId: root.id })}
                  />
                ))}
              </div>
            </div>
          ) : null}

          {addChoice.kind === "movie" ? (
            <div>
              <div className="tv-field__label">Monitoring</div>
              <div className="tv-chip-row" style={{ marginBottom: 16 }}>
                <OptionChip
                  label="Monitored"
                  active={addChoice.monitored !== false}
                  onClick={() => setAddChoice({ ...addChoice, monitored: true })}
                />
                <OptionChip
                  label="Not monitored"
                  active={addChoice.monitored === false}
                  onClick={() => setAddChoice({ ...addChoice, monitored: false })}
                />
              </div>
              <TvButton
                label="Add without searching"
                variant="secondary"
                disabled={actionBusy}
                onClick={() => {
                  setActionError(null);
                  setPendingConfirm({
                    kind: "add",
                    choice: { ...addChoice, search: false },
                    confirmLabel: "Add",
                  });
                }}
              />
            </div>
          ) : (
            <div>
              <div className="tv-field__label">Monitor mode</div>
              <div className="tv-chip-row" style={{ marginBottom: 0 }}>
                {SERIES_MONITOR_OPTIONS.map((opt) => (
                  <OptionChip
                    key={opt.value}
                    label={opt.label}
                    active={(addChoice.monitor ?? "all") === opt.value}
                    onClick={() =>
                      setAddChoice({
                        ...addChoice,
                        monitor: opt.value,
                        search: opt.value !== "none",
                      })
                    }
                  />
                ))}
              </div>
            </div>
          )}
        </div>
      ) : null}

      {userRequestBanner ? (
        <div className="tv-panel" style={{ padding: "24px 32px" }}>
          <div style={{ fontSize: 24, fontWeight: 700 }}>
            Your request · {userRequestBanner.label}
          </div>
          <div style={{ marginTop: 6, fontSize: 22, color: "var(--color-muted-foreground)" }}>
            {userRequestBanner.detail}
          </div>
        </div>
      ) : null}

      {titleView.keywords.length > 0 ? (
        <div style={{ display: "flex", flexWrap: "wrap", marginBottom: 32 }}>
          {titleView.keywords.slice(0, 10).map((keyword) => (
            <span
              key={keyword}
              className="tv-pill"
              style={{ marginRight: 12, marginBottom: 10 }}
            >
              {keyword}
            </span>
          ))}
        </div>
      ) : null}

      {titleView.people.length > 0 ? (
        <section className="tv-rail">
          <div className="tv-rail__header">
            <h2 className="tv-rail__title">Cast &amp; crew</h2>
          </div>
          <div className="tv-rail__track">
            {titleView.people.map((person) => (
              <PersonTile
                key={`${person.id}-${person.role}-${person.name}`}
                person={person}
                serverUrl={serverUrl}
                token={token}
              />
            ))}
          </div>
        </section>
      ) : null}

      {relatedLoading && relatedRows === null ? (
        <TvStatePanel tone="loading" title="Loading related titles…" />
      ) : relatedError && relatedRows === null ? (
        <TvStatePanel
          tone="error"
          title="Related titles did not load"
          message={relatedError}
          actionLabel="Try again"
          onAction={() => setRelatedTick((tick) => tick + 1)}
        />
      ) : (
        nonEmptyRelated.map((row) => (
          <TvMediaRail key={`related-${row.id}`} title={row.title}>
            {row.cards.map((relCard) => {
              const subtitle =
                relCard.year && relCard.year > 0
                  ? String(relCard.year)
                  : relCard.mediaType === "movie"
                    ? "Movie"
                    : "Series";
              return (
                <TvPosterCard
                  key={`${row.id}-${relCard.mediaType}-${relCard.tmdbId}`}
                  title={relCard.title}
                  subtitle={subtitle}
                  serverUrl={serverUrl}
                  token={token}
                  posterUrl={relCard.poster}
                  status={exploreCardStatus(relCard)}
                  progress={relCard.libraryStatus === "downloading" ? relCard.progress : null}
                  onClick={() => openRelatedCard(relCard)}
                />
              );
            })}
          </TvMediaRail>
        ))
      )}

      {confirmDialogProps ? (
        <TvConfirmDialog
          open={Boolean(pendingConfirm)}
          title={confirmDialogProps.title}
          message={confirmDialogProps.message}
          confirmLabel={confirmDialogProps.confirmLabel}
          onConfirm={handleConfirmSubmit}
          onCancel={() => {
            if (!actionBusy) {
              setPendingConfirm(null);
            }
          }}
        />
      ) : null}
    </div>
  );
}
