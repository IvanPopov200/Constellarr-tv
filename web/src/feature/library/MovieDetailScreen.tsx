import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  type AutoSearchResult,
  formatBytes,
  formatDuration,
  formatRelativeOrDate,
  type IndexerFailure,
  isAbortError,
  type MediaFile,
  type Movie,
  MoviesApi,
  Permissions,
  type PlaybackTarget,
  type StatusModel,
  statusForLibraryWord,
} from "../../api";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvConfirmDialog,
  TvProgressBar,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

const POLL_INTERVAL_MS = 20_000;

type PendingConfirm = "refresh" | "autoSearch" | null;

interface ActionNotice {
  tone: "success" | "info" | "signal" | "destructive";
  title: string;
  message?: string | null;
  warning?: string | null;
}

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

function bestFile(files: MediaFile[]): MediaFile | null {
  let best: MediaFile | null = null;
  for (const file of usableFiles(files)) {
    if (!best || file.score > best.score) best = file;
  }
  return best;
}

function fileName(path: string): string {
  const idx = Math.max(path.lastIndexOf("/"), path.lastIndexOf("\\"));
  const base = idx >= 0 ? path.slice(idx + 1) : path;
  return base.trim().length > 0 ? base : path;
}

function indexerFailureWarning(failures: IndexerFailure[]): string | null {
  if (failures.length === 0) return null;
  const details = failures
    .map((f) => {
      const retryNote = f.until?.trim() ? `, tried again ${formatRelativeOrDate(f.until)}` : "";
      return `${f.indexer}: ${f.error}${retryNote}`;
    })
    .join("; ");
  return `Not every indexer answered, so results may be missing. ${details}.`;
}

function describeAutoSearchResult(result: AutoSearchResult): ActionNotice {
  const warning = indexerFailureWarning(result.failures);
  const reason = result.reason?.trim() || null;
  if (result.grabbed > 0) {
    const titles = result.jobs.map((j) => j.title.trim()).filter((t) => t.length > 0);
    let base: string;
    if (result.grabbed === 1) {
      base = titles[0] ? `${titles[0]} is now queued to download.` : "Queued 1 download.";
    } else {
      const suffix =
        titles.length === 0
          ? ""
          : titles.length <= 3
            ? `: ${titles.join(", ")}`
            : `: ${titles.slice(0, 3).join(", ")} and ${titles.length - 3} more`;
      base = `Queued ${result.grabbed} downloads${suffix}.`;
    }
    return {
      tone: "success",
      title: result.grabbed === 1 ? "Download started" : "Downloads started",
      message: reason ? `${base} ${reason}` : base,
      warning,
    };
  }
  const checked =
    result.considered > 0
      ? `Considered ${result.considered} ${result.considered === 1 ? "release" : "releases"}.`
      : "";
  const detail =
    reason ?? (result.considered > 0 ? "None fits the quality profile." : "No releases were found.");
  return {
    tone: "info",
    title: "No release grabbed",
    message: [checked, detail].filter((p) => p.length > 0).join(" "),
    warning,
  };
}

function autoSearchMessage(title: string, hasFiles: boolean): string {
  if (hasFiles) {
    return `Constellarr will search your indexers for ${title} and immediately start downloading the best upgrade that fits the quality profile, which may replace its existing file.`;
  }
  return `Constellarr will search your indexers for ${title} and immediately start downloading the best release that fits the quality profile.`;
}

function detailStatusForMovie(movie: Movie, livePercent: number | null): StatusModel {
  const hasFile = usableFiles(movie.files).length > 0;
  if (!FLAVOR.features.downloads) {
    return hasFile
      ? { label: "Available", tone: "success" }
      : { label: "Unavailable", tone: "faint" };
  }
  return (
    statusForLibraryWord(movie.status, {
      progress: livePercent ?? movie.progress,
      error: movie.error,
      releaseDate: movie.metadata.released,
    }) ?? (hasFile ? { label: "Downloaded", tone: "neutral" } : { label: "Missing", tone: "signal" })
  );
}

function NoticeBanner({ notice }: { notice: ActionNotice }) {
  const borderMap = {
    success: "rgba(48, 209, 88, 0.45)",
    info: "rgba(100, 210, 255, 0.45)",
    signal: "rgba(255, 159, 10, 0.45)",
    destructive: "rgba(255, 69, 58, 0.45)",
  };
  const colorMap = {
    success: "var(--color-success)",
    info: "var(--color-info)",
    signal: "var(--color-signal)",
    destructive: "var(--color-destructive)",
  };
  return (
    <div
      role="status"
      className="tv-panel"
      style={{ borderColor: borderMap[notice.tone], padding: "22px 30px" }}
    >
      <div style={{ fontSize: 24, fontWeight: 700, color: colorMap[notice.tone] }}>
        {notice.title}
      </div>
      {notice.message ? (
        <div
          style={{
            marginTop: 6,
            fontSize: 22,
            lineHeight: 1.45,
            color: "var(--color-muted-foreground)",
          }}
        >
          {notice.message}
        </div>
      ) : null}
      {notice.warning ? (
        <div
          style={{
            marginTop: 10,
            fontSize: 21,
            lineHeight: 1.4,
            color: "var(--color-signal)",
          }}
        >
          {notice.warning}
        </div>
      ) : null}
    </div>
  );
}

export function MovieDetailScreen(props: {
  movieId: string;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onPlay: (target: PlaybackTarget) => void;
  onBack: () => void;
}): JSX.Element {
  const { movieId, signedIn, session, onPlay, onBack } = props;

  const canReadLibrary = useMemo(
    () =>
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_READ) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_READ)),
    [session, signedIn.user],
  );
  const canWriteLibrary = useMemo(
    () =>
      FLAVOR.features.downloads &&
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_WRITE) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_WRITE)),
    [session, signedIn.user],
  );

  const [movie, setMovie] = useState<Movie | null>(null);
  const [livePercent, setLivePercent] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [pendingConfirm, setPendingConfirm] = useState<PendingConfirm>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [notice, setNotice] = useState<ActionNotice | null>(null);
  const [sseConnected, setSseConnected] = useState<boolean>(() => session.sseConnected);

  const mountedRef = useRef(true);
  const movieRef = useRef<Movie | null>(null);
  movieRef.current = movie;
  const connectionKey = `${signedIn.connection.serverUrl}|${signedIn.connection.token}`;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setMovie(null);
    setLivePercent(null);
    setLoading(true);
    setLoadError(null);
    setPendingConfirm(null);
    setActionBusy(false);
    setNotice(null);
  }, [movieId, connectionKey]);

  useEffect(() => {
    setSseConnected(session.sseConnected);
    return session.subscribeSse(setSseConnected);
  }, [session]);

  useBackHandler(() => {
    onBack();
    return true;
  }, pendingConfirm === null);

  const loadMovie = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!canReadLibrary) return;
      if (!silent) {
        setLoading(true);
        setLoadError(null);
      }
      try {
        const fetched = await MoviesApi.getMovie(signedIn.api, movieId, signal);
        if (!mountedRef.current || signal?.aborted) return;
        setMovie(fetched);
        setLoading(false);
        setLoadError(null);
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setLoading(false);
        setLoadError(describeError(err));
      }
    },
    [canReadLibrary, movieId, signedIn.api],
  );

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    const controller = new AbortController();
    void loadMovie(false, controller.signal);
    return () => controller.abort();
  }, [canReadLibrary, connectionKey, loadMovie, movieId, signedIn.user]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    return session.subscribeEvents((event) => {
      if (event.type === "progress") {
        if (FLAVOR.features.downloads) {
          const cur = movieRef.current;
          if (
            cur &&
            cur.jobId &&
            cur.status === "downloading" &&
            cur.jobId === event.transfer.id &&
            Number.isFinite(event.transfer.percent)
          ) {
            setLivePercent(Math.floor(Math.max(0, Math.min(100, event.transfer.percent))));
          }
        }
        return;
      }
      if (event.type === "topicChanged") {
        if (event.topic === "movies" && (event.id === null || event.id === movieId)) {
          void loadMovie(true);
        } else if (
          FLAVOR.features.downloads &&
          (event.topic === "downloads" || event.topic === "torrents")
        ) {
          void loadMovie(true);
        }
        return;
      }
      if (event.type === "resync") {
        void loadMovie(true);
      }
    });
  }, [canReadLibrary, loadMovie, movieId, session, signedIn.user]);

  useEffect(() => {
    if (sseConnected || signedIn.user === null || !canReadLibrary) return;
    const timer = window.setInterval(() => {
      void loadMovie(true);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [canReadLibrary, loadMovie, signedIn.user, sseConnected]);

  if (signedIn.user === null) {
    if (signedIn.unreachable) {
      return (
        <div>
          <TvStatePanel
            tone="error"
            title="Server unreachable"
            message={`Could not reach ${signedIn.connection.serverUrl}.`}
            actionLabel="Retry"
            onAction={() => session.recheckAuth()}
          />
          <div style={{ display: "flex", justifyContent: "center" }}>
            <TvButton label="Back" variant="secondary" onClick={onBack} />
          </div>
        </div>
      );
    }
    return <TvStatePanel tone="loading" title="Connecting to server…" />;
  }

  if (!canReadLibrary) {
    return (
      <TvStatePanel
        tone="neutral"
        title="Library access denied"
        message="Your account does not have permission to view this movie."
        actionLabel="Go back"
        onAction={onBack}
      />
    );
  }

  if (loading && !movie) {
    return <TvStatePanel tone="loading" title="Loading movie…" />;
  }

  if (!movie) {
    return (
      <div>
        <TvStatePanel
          tone="error"
          title="Could not load movie"
          message={loadError ?? "This movie could not be found."}
          actionLabel="Retry"
          onAction={() => {
            void loadMovie(false);
          }}
        />
        <div style={{ display: "flex", justifyContent: "center" }}>
          <TvButton label="Back" variant="secondary" onClick={onBack} />
        </div>
      </div>
    );
  }

  const title = movie.metadata.title.trim() || "Untitled";
  const usable = usableFiles(movie.files);
  const playableFile = bestFile(movie.files);
  const effectivePercent =
    movie.status === "downloading" ? (livePercent ?? movie.progress ?? null) : null;
  const status = detailStatusForMovie(movie, effectivePercent);
  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;

  const executeConfirm = async (action: Exclude<PendingConfirm, null>) => {
    if (actionBusy) return;
    setActionBusy(true);
    setPendingConfirm(null);
    try {
      if (action === "refresh") {
        const updated = await MoviesApi.refreshMovie(signedIn.api, movie.id);
        if (!mountedRef.current) return;
        setMovie(updated);
        setNotice({ tone: "success", title: "Metadata refreshed." });
      } else {
        const result = await MoviesApi.autoSearch(signedIn.api, movie.id);
        if (!mountedRef.current) return;
        setNotice(describeAutoSearchResult(result));
        void loadMovie(true);
      }
    } catch (err) {
      if (!mountedRef.current) return;
      setNotice({
        tone: "destructive",
        title: action === "refresh" ? "Refresh failed" : "Auto-search failed",
        message: describeError(err),
      });
    } finally {
      if (mountedRef.current) setActionBusy(false);
    }
  };

  return (
    <div style={{ paddingBottom: 48 }}>
      <div className="tv-detail-top">
        <div className="tv-detail-poster">
          <TvImage
            serverUrl={serverUrl}
            token={token}
            src={movie.metadata.poster}
            alt={title}
            pixelWidth={480}
            className="tv-poster-card__img"
          />
        </div>

        <div className="tv-detail-info">
          <div className="tv-hero__eyebrow" style={{ marginBottom: 8 }}>
            {movie.collection.trim() || "Movie"}
          </div>
          <h1 className="tv-page-title">{title}</h1>

          <div className="tv-detail-meta tabular-nums">
            <TvStatusPill status={status} />
            {movie.metadata.year > 0 ? <span>{movie.metadata.year}</span> : null}
            {movie.metadata.runtime > 0 ? (
              <span>{formatDuration(movie.metadata.runtime * 60)}</span>
            ) : null}
            {movie.metadata.rating != null && movie.metadata.rating > 0 ? (
              <span>★ {movie.metadata.rating.toFixed(1)}</span>
            ) : null}
            {movie.metadata.certification.trim() ? (
              <span>{movie.metadata.certification.trim()}</span>
            ) : null}
            {playableFile && playableFile.quality.trim() ? (
              <span className="tv-pill" style={{ color: "var(--color-foreground)" }}>
                {playableFile.quality}
              </span>
            ) : null}
          </div>

          {movie.metadata.genres.length > 0 ? (
            <div style={{ display: "flex", flexWrap: "wrap", marginTop: 14 }}>
              {movie.metadata.genres.map((genre) => (
                <span
                  key={genre}
                  className="tv-pill"
                  style={{ marginRight: 10, marginBottom: 8, color: "var(--color-foreground)" }}
                >
                  {genre}
                </span>
              ))}
            </div>
          ) : null}

          {movie.metadata.plot.trim() ? (
            <p className="tv-detail-plot">{movie.metadata.plot}</p>
          ) : null}

          {FLAVOR.features.downloads &&
          movie.status === "downloading" &&
          effectivePercent != null ? (
            <div style={{ marginTop: 22, maxWidth: 520 }}>
              <TvProgressBar percent={effectivePercent} tone="signal" />
            </div>
          ) : null}

          <div className="tv-detail-actions">
            {playableFile ? (
              <TvButton
                label="Play"
                variant="primary"
                defaultFocus
                onClick={() => onPlay({ kind: "movie", id: movie.id })}
              />
            ) : null}
            <TvButton
              label="Back"
              variant="secondary"
              defaultFocus={!playableFile}
              onClick={onBack}
            />
            {canWriteLibrary ? (
              <>
                <TvButton
                  label={actionBusy ? "Working…" : "Refresh metadata"}
                  variant="secondary"
                  disabled={actionBusy}
                  onClick={() => setPendingConfirm("refresh")}
                />
                <TvButton
                  label={playableFile ? "Auto-search upgrade" : "Auto-search"}
                  variant="secondary"
                  disabled={actionBusy}
                  onClick={() => setPendingConfirm("autoSearch")}
                />
              </>
            ) : null}
          </div>
        </div>
      </div>

      {notice ? <NoticeBanner notice={notice} /> : null}

      {FLAVOR.features.downloads && movie.error.trim().length > 0 ? (
        <NoticeBanner
          notice={{ tone: "destructive", title: "Last error", message: movie.error }}
        />
      ) : null}

      {movie.metadata.directors.length > 0 ||
      movie.metadata.cast.length > 0 ||
      movie.metadata.ratings.length > 0 ? (
        <section className="tv-panel">
          <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
            Details
          </h2>
          {movie.metadata.directors.length > 0 ? (
            <div style={{ marginBottom: 12, fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                {movie.metadata.directors.length === 1 ? "Director" : "Directors"}
              </strong>
              <span>{movie.metadata.directors.join(", ")}</span>
            </div>
          ) : null}
          {movie.metadata.cast.length > 0 ? (
            <div style={{ marginBottom: 12, fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                Cast
              </strong>
              <span>{movie.metadata.cast.slice(0, 8).join(", ")}</span>
            </div>
          ) : null}
          {movie.metadata.ratings.length > 0 ? (
            <div className="tabular-nums" style={{ fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                Ratings
              </strong>
              <span>
                {movie.metadata.ratings.map((r) => `${r.source}: ${r.value}`).join(" · ")}
              </span>
            </div>
          ) : null}
        </section>
      ) : null}

      {movie.files.length > 0 ? (
        <section className="tv-panel">
          <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
            {movie.files.length === 1 ? "File" : `Files (${movie.files.length})`}
          </h2>
          {movie.files.map((file, index) => {
            const facts = [
              file.quality.trim() || null,
              file.size > 0 ? formatBytes(file.size) : null,
            ]
              .filter((v): v is string => Boolean(v))
              .join(" · ");
            return (
              <div
                key={`${file.rootId}:${file.path}:${index}`}
                style={{
                  background: "var(--color-inset)",
                  border: "1px solid var(--color-border)",
                  borderRadius: "var(--radius-md)",
                  padding: "18px 24px",
                  marginBottom: index < movie.files.length - 1 ? 14 : 0,
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                }}
              >
                <div style={{ flex: 1, minWidth: 0, marginRight: 24 }}>
                  <div
                    style={{
                      fontSize: 23,
                      fontWeight: 600,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                    }}
                  >
                    {fileName(file.path)}
                  </div>
                  {facts ? (
                    <div
                      className="tabular-nums"
                      style={{ marginTop: 4, fontSize: 20, color: "var(--color-muted-foreground)" }}
                    >
                      {facts}
                    </div>
                  ) : null}
                </div>
                {file.missing ? (
                  <TvStatusPill status={{ label: "Missing on disk", tone: "destructive" }} />
                ) : file.quality.trim() ? (
                  <span className="tv-pill" style={{ color: "var(--color-foreground)" }}>
                    {file.quality}
                  </span>
                ) : null}
              </div>
            );
          })}
        </section>
      ) : null}

      {canWriteLibrary ? (
        <TvConfirmDialog
          open={pendingConfirm !== null}
          title={
            pendingConfirm === "refresh"
              ? `Refresh metadata for ${title}?`
              : `Search automatically for ${title}?`
          }
          message={
            pendingConfirm === "refresh"
              ? "Constellarr will reload title details, artwork, and ratings from your metadata provider."
              : autoSearchMessage(title, usable.length > 0)
          }
          confirmLabel={pendingConfirm === "refresh" ? "Refresh" : "Search & download"}
          cancelLabel="Cancel"
          onConfirm={() => {
            if (pendingConfirm) void executeConfirm(pendingConfirm);
          }}
          onCancel={() => setPendingConfirm(null)}
        />
      ) : null}
    </div>
  );
}
