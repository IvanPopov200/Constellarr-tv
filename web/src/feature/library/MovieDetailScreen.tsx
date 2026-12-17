import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  formatBytes,
  formatDuration,
  formatFailureReason,
  isAbortError,
  type MediaFile,
  type Movie,
  MoviesApi,
  Permissions,
  type PlaybackTarget,
  type StatusModel,
  statusForLibraryWord,
} from "../../api";
import { LibraryTrailer } from "../../ui/TrailerButton";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvProgressBar,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

const POLL_INTERVAL_MS = 20_000;

import { ReleasePicker } from "./ReleasePicker";

interface ActionNotice {
  tone: "success" | "info" | "signal" | "destructive";
  title: string;
  message?: string | null;
  warning?: string | null;
  actionLabel?: string;
  onAction?: () => void;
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

function detailStatusForMovie(movie: Movie, livePercent: number | null, failureReason: string): StatusModel {
  const hasFile = usableFiles(movie.files).length > 0;
  if (!FLAVOR.features.downloads) {
    return hasFile
      ? { label: "Available", tone: "success" }
      : { label: "Unavailable", tone: "faint" };
  }
  const isFailed = movie.status === "failed" || movie.status === "import-failed";
  if (isFailed && failureReason.length > 0) {
    return { label: "Failed", tone: "destructive" };
  }
  return (
    statusForLibraryWord(movie.status, {
      progress: livePercent ?? movie.progress,
      error: failureReason || movie.error,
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
      style={{
        borderColor: borderMap[notice.tone],
        padding: "22px 30px",
        display: "flex",
        alignItems: "center",
        justifyContent: "space-between",
        gap: 24,
      }}
    >
      <div style={{ flex: 1, minWidth: 0 }}>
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
      {notice.actionLabel && notice.onAction ? (
        <div style={{ flexShrink: 0 }}>
          <TvButton label={notice.actionLabel} variant="secondary" onClick={notice.onAction} />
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
  const canWriteLibrary = FLAVOR.features.downloads && session.can(Permissions.LIBRARY_WRITE);

  const [movie, setMovie] = useState<Movie | null>(null);
  const [livePercent, setLivePercent] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [choosing, setChoosing] = useState(false);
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
    setChoosing(false);
  }, [movieId, connectionKey]);

  useEffect(() => {
    setSseConnected(session.sseConnected);
    return session.subscribeSse(setSseConnected);
  }, [session]);

  useBackHandler(() => {
    onBack();
    return true;
  }, !choosing);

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
  const playableFile = bestFile(movie.files);
  const effectivePercent =
    movie.status === "downloading" ? (livePercent ?? movie.progress ?? null) : null;
  const isFailed = movie.status === "failed" || movie.status === "import-failed";
  const failureReason = FLAVOR.features.downloads ? formatFailureReason(movie.error) : "";
  const status = detailStatusForMovie(movie, effectivePercent, failureReason);
  const releaseLabel = isFailed ? "Choose another release" : "Choose release";
  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;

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
            ) : canWriteLibrary ? (
              <TvButton
                label={releaseLabel}
                variant="primary"
                defaultFocus
                onClick={() => setChoosing(true)}
              />
            ) : null}
            <TvButton
              label="Back"
              variant="secondary"
              defaultFocus={!playableFile && !canWriteLibrary}
              onClick={onBack}
            />
            {FLAVOR.features.explore && <LibraryTrailer client={signedIn.api} type="movie" imdbId={movie.metadata.imdbId} />}
            {playableFile && canWriteLibrary && (
              <TvButton label={releaseLabel} onClick={() => setChoosing(true)} />
            )}
          </div>
        </div>
      </div>


      {FLAVOR.features.downloads && failureReason.length > 0 ? (
        <NoticeBanner
          notice={{
            tone: "destructive",
            title: isFailed ? "Download failed" : "Last error",
            message: failureReason,
            actionLabel: canWriteLibrary ? releaseLabel : undefined,
            onAction: canWriteLibrary ? () => setChoosing(true) : undefined,
          }}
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

      {canWriteLibrary && choosing && (
        <ReleasePicker
          client={signedIn.api}
          id={movie.id}
          label={title}
          onGrabbed={() => void loadMovie(true)}
          onClose={() => setChoosing(false)}
        />
      )}
    </div>
  );
}
