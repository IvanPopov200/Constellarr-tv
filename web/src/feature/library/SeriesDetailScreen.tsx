import { ReleasePicker } from "./ReleasePicker";
import type { TvTarget } from "../../api";
import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  type Episode,
  formatBytes,
  formatDate,
  formatEpisodeCode,
  formatFailureReason,
  isAbortError,
  type MediaFile,
  Permissions,
  type PlaybackTarget,
  type Series,
  type StatusModel,
  statusForLibraryWord,
  TvApi,
  UNKNOWN_VALUE,
} from "../../api";
import { LibraryTrailer } from "../../ui/TrailerButton";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler, usePointerFocusHandlers } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import { TvButton, TvStatePanel, TvStatusPill } from "../../ui/TvPrimitives";

const POLL_INTERVAL_MS = 20_000;

interface SeasonGroup {
  season: number;
  episodes: Episode[];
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

function seasonLabel(season: number): string {
  return season === 0 ? "Specials" : `Season ${season}`;
}

function groupSeasons(episodes: Episode[]): SeasonGroup[] {
  const map = new Map<number, Episode[]>();
  for (const ep of episodes) {
    const list = map.get(ep.season);
    if (list) list.push(ep);
    else map.set(ep.season, [ep]);
  }
  return Array.from(map.entries())
    .sort(([a], [b]) => {
      if (a === b) return 0;
      if (a === 0) return 1;
      if (b === 0) return -1;
      return a - b;
    })
    .map(([season, list]) => ({
      season,
      episodes: [...list].sort((x, y) => x.number - y.number),
    }));
}

function pickNextPlayableEpisode(episodes: Episode[]): Episode | null {
  const grouped = groupSeasons(episodes);
  for (const group of grouped) {
    if (group.season <= 0) continue;
    const hit = group.episodes.find((ep) => usableFiles(ep.files).length > 0);
    if (hit) return hit;
  }
  for (const group of grouped) {
    if (group.season !== 0) continue;
    const hit = group.episodes.find((ep) => usableFiles(ep.files).length > 0);
    if (hit) return hit;
  }
  return null;
}

function isFailedWord(status: string): boolean {
  return status === "failed" || status === "import-failed";
}

function failedTvTarget(show: Series): TvTarget {
  const failedEpisodes = show.episodes.filter((ep) => isFailedWord(ep.status));
  if (failedEpisodes.length === 1) {
    const ep = failedEpisodes[0]!;
    return { season: ep.season, episode: ep.number };
  }
  const seasons = Array.from(new Set(failedEpisodes.map((ep) => ep.season)));
  if (seasons.length === 1) {
    return { season: seasons[0]!, episode: 0 };
  }
  return { season: -1, episode: 0 };
}

function seriesStatusPill(show: Series, failureReason: string): StatusModel {
  if (!FLAVOR.features.downloads) {
    return show.downloaded > 0
      ? { label: "Available", tone: "success" }
      : { label: "Unavailable", tone: "faint" };
  }
  if (isFailedWord(show.status) && failureReason.length > 0) {
    return { label: "Failed", tone: "destructive" };
  }
  return (
    statusForLibraryWord(show.status || (show.monitored ? "missing" : "unmonitored"), {
      error: failureReason || show.error,
    }) ??
    (show.downloaded > 0
      ? { label: "Downloaded", tone: "neutral" }
      : { label: "Missing", tone: "signal" })
  );
}

function episodeStatusPill(episode: Episode, failureReason: string): StatusModel {
  const hasFile = usableFiles(episode.files).length > 0;
  if (!FLAVOR.features.downloads) {
    return hasFile
      ? { label: "Available", tone: "success" }
      : { label: "Unavailable", tone: "faint" };
  }
  if (isFailedWord(episode.status) && failureReason.length > 0) {
    return { label: "Failed", tone: "destructive" };
  }
  return (
    statusForLibraryWord(episode.status || (hasFile ? "downloaded" : episode.monitored ? "missing" : "unmonitored"), {
      error: failureReason || episode.error,
      releaseDate: episode.airDate,
    }) ??
    (hasFile
      ? { label: "Downloaded", tone: "neutral" }
      : { label: episode.monitored ? "Missing" : "Unmonitored", tone: episode.monitored ? "signal" : "faint" })
  );
}

export function SeriesDetailScreen(props: {
  seriesId: string;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onPlay: (target: PlaybackTarget) => void;
  onBack: () => void;
}): JSX.Element {
  const { seriesId, signedIn, session, onPlay, onBack } = props;
  const pointer = usePointerFocusHandlers();

  const canReadLibrary = useMemo(
    () =>
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_READ) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_READ)),
    [session, signedIn.user],
  );

  const canChoose = FLAVOR.features.downloads && session.can(Permissions.LIBRARY_WRITE);
  const [target, setTarget] = useState<TvTarget | null>(null);
  const [series, setSeries] = useState<Series | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [selectedSeason, setSelectedSeason] = useState<number | null>(null);
  const [sseConnected, setSseConnected] = useState<boolean>(() => session.sseConnected);

  const mountedRef = useRef(true);
  const connectionKey = `${signedIn.connection.serverUrl}|${signedIn.connection.token}`;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setSeries(null);
    setTarget(null);
    setLoading(true);
    setLoadError(null);
    setSelectedSeason(null);
  }, [seriesId, connectionKey]);

  useEffect(() => {
    setSseConnected(session.sseConnected);
    return session.subscribeSse(setSseConnected);
  }, [session]);

  useBackHandler(() => {
    onBack();
    return true;
  }, !target);

  const loadSeries = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!canReadLibrary) return;
      if (!silent) {
        setLoading(true);
        setLoadError(null);
      }
      try {
        const fetched = await TvApi.getSeries(signedIn.api, seriesId, signal);
        if (!mountedRef.current || signal?.aborted) return;
        setSeries(fetched);
        setLoading(false);
        setLoadError(null);
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setLoading(false);
        setLoadError(describeError(err));
      }
    },
    [canReadLibrary, seriesId, signedIn.api],
  );

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    const controller = new AbortController();
    void loadSeries(false, controller.signal);
    return () => controller.abort();
  }, [canReadLibrary, connectionKey, loadSeries, seriesId, signedIn.user]);

  useEffect(() => {
    if (signedIn.user === null || !canReadLibrary) return;
    return session.subscribeEvents((event) => {
      if (event.type === "topicChanged") {
        if (event.topic === "tv" && (event.id === null || event.id === seriesId)) {
          void loadSeries(true);
        } else if (
          FLAVOR.features.downloads &&
          (event.topic === "downloads" || event.topic === "torrents")
        ) {
          void loadSeries(true);
        }
        return;
      }
      if (event.type === "resync") {
        void loadSeries(true);
      }
    });
  }, [canReadLibrary, loadSeries, seriesId, session, signedIn.user]);

  useEffect(() => {
    if (sseConnected || signedIn.user === null || !canReadLibrary) return;
    const timer = window.setInterval(() => {
      void loadSeries(true);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [canReadLibrary, loadSeries, signedIn.user, sseConnected]);

  const seasons = useMemo(() => (series ? groupSeasons(series.episodes) : []), [series]);
  const activeSeasonNumber = useMemo(() => {
    if (selectedSeason !== null && seasons.some((g) => g.season === selectedSeason)) {
      return selectedSeason;
    }
    return seasons[0]?.season ?? null;
  }, [seasons, selectedSeason]);

  const activeSeasonGroup = useMemo(
    () => seasons.find((g) => g.season === activeSeasonNumber) ?? null,
    [seasons, activeSeasonNumber],
  );

  const nextPlayable = useMemo(
    () => (series ? pickNextPlayableEpisode(series.episodes) : null),
    [series],
  );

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
        message="Your account does not have permission to view this series."
        actionLabel="Go back"
        onAction={onBack}
      />
    );
  }

  if (loading && !series) {
    return <TvStatePanel tone="loading" title="Loading series…" />;
  }

  if (!series) {
    return (
      <div>
        <TvStatePanel
          tone="error"
          title="Could not load series"
          message={loadError ?? "This series could not be found."}
          actionLabel="Retry"
          onAction={() => {
            void loadSeries(false);
          }}
        />
        <div style={{ display: "flex", justifyContent: "center" }}>
          <TvButton label="Back" variant="secondary" onClick={onBack} />
        </div>
      </div>
    );
  }

  const title = series.metadata.title.trim() || "Untitled";
  const regularSeasonCount = seasons.filter((s) => s.season > 0).length;
  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const seriesFailed = isFailedWord(series.status);
  const anyEpisodeFailed = series.episodes.some((ep) => isFailedWord(ep.status));
  const hasFailure = seriesFailed || anyEpisodeFailed;
  const recoveryTarget = failedTvTarget(series);
  const seriesFailureReason = FLAVOR.features.downloads ? formatFailureReason(series.error) : "";
  const status = seriesStatusPill(series, seriesFailureReason);
  const activeSeasonFailed = Boolean(
    activeSeasonGroup?.episodes.some((ep) => isFailedWord(ep.status)),
  );

  return (
    <div style={{ paddingBottom: 48 }}>
      <div className="tv-detail-top">
        <div className="tv-detail-poster">
          <TvImage
            serverUrl={serverUrl}
            token={token}
            src={series.metadata.poster}
            alt={title}
            pixelWidth={480}
            className="tv-poster-card__img"
          />
        </div>

        <div className="tv-detail-info">
          <div className="tv-hero__eyebrow" style={{ marginBottom: 8 }}>
            TV Series
          </div>
          <h1 className="tv-page-title">{title}</h1>

          <div className="tv-detail-meta tabular-nums">
            <TvStatusPill status={status} />
            {series.metadata.year > 0 ? <span>{series.metadata.year}</span> : null}
            {regularSeasonCount > 0 ? (
              <span>
                {regularSeasonCount} {regularSeasonCount === 1 ? "season" : "seasons"}
              </span>
            ) : null}
            {series.total > 0 ? (
              <span>
                {series.downloaded} of {series.total} episodes
              </span>
            ) : null}
            {series.metadata.rating != null && series.metadata.rating > 0 ? (
              <span>★ {series.metadata.rating.toFixed(1)}</span>
            ) : null}
            {series.metadata.certification.trim() ? (
              <span>{series.metadata.certification.trim()}</span>
            ) : null}
          </div>

          {series.metadata.genres.length > 0 ? (
            <div style={{ display: "flex", flexWrap: "wrap", marginTop: 14 }}>
              {series.metadata.genres.map((genre) => (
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

          {series.metadata.plot.trim() ? (
            <p className="tv-detail-plot">{series.metadata.plot}</p>
          ) : null}

          <div className="tv-detail-actions">
            {nextPlayable ? (
              <TvButton
                label={`Play ${formatEpisodeCode(nextPlayable.season, nextPlayable.number)}`}
                variant="primary"
                defaultFocus
                onClick={() =>
                  onPlay({
                    kind: "episode",
                    seriesId: series.id,
                    episodeId: nextPlayable.id,
                  })
                }
              />
            ) : canChoose ? (
              <TvButton
                label={hasFailure ? "Choose another release" : "Series releases"}
                variant="primary"
                defaultFocus
                onClick={() =>
                  setTarget(hasFailure ? recoveryTarget : { season: -1, episode: 0 })
                }
              />
            ) : null}
            {canChoose && (nextPlayable || (hasFailure && recoveryTarget.season >= 0)) && (
              <TvButton
                label="Series releases"
                onClick={() => setTarget({ season: -1, episode: 0 })}
              />
            )}
            <TvButton
              label="Back"
              variant="secondary"
              defaultFocus={!nextPlayable && !canChoose}
              onClick={onBack}
            />
            {FLAVOR.features.explore && <LibraryTrailer client={signedIn.api} type="tv" imdbId={series.metadata.imdbId} />}
          </div>
        </div>
      </div>

      {canChoose && target && (
        <ReleasePicker
          client={signedIn.api}
          id={series.id}
          target={target}
          label={[series.metadata.title, target.episode ? formatEpisodeCode(target.season, target.episode)
            : target.season >= 0 ? seasonLabel(target.season) : ""].filter(Boolean).join(" · ")}
          onGrabbed={() => void loadSeries(true)}
          onClose={() => setTarget(null)}
        />
      )}
      {FLAVOR.features.downloads && seriesFailureReason.length > 0 ? (
        <div
          role="alert"
          className="tv-panel"
          style={{
            borderColor: "rgba(255, 69, 58, 0.45)",
            padding: "22px 30px",
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            gap: 24,
          }}
        >
          <div style={{ flex: 1, minWidth: 0 }}>
            <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-destructive)" }}>
              {seriesFailed ? "Download failed" : "Last error"}
            </div>
            <div style={{ marginTop: 6, fontSize: 22, color: "var(--color-muted-foreground)" }}>
              {seriesFailureReason}
            </div>
          </div>
          {canChoose ? (
            <div style={{ flexShrink: 0 }}>
              <TvButton
                label={seriesFailed || anyEpisodeFailed ? "Choose another release" : "Choose release"}
                variant="secondary"
                onClick={() => setTarget(failedTvTarget(series))}
              />
            </div>
          ) : null}
        </div>
      ) : null}

      {seasons.length > 0 ? (
        <section style={{ marginBottom: 36 }}>
          <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
            Episodes
          </h2>

          <div className="tv-chip-row" role="tablist" aria-label="Seasons">
            {canChoose && activeSeasonGroup && (
              <TvButton
                label={
                  activeSeasonFailed
                    ? `Choose another release for ${seasonLabel(activeSeasonGroup.season)}`
                    : `Releases for ${seasonLabel(activeSeasonGroup.season)}`
                }
                onClick={() => setTarget({ season: activeSeasonGroup.season, episode: 0 })}
              />
            )}
            {seasons.map((group) => {
              const active = group.season === activeSeasonNumber;
              return (
                <button
                  key={`season:${group.season}`}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  data-focusable="true"
                  className={`tv-chip ${active ? "tv-chip--active" : ""}`}
                  onClick={() => setSelectedSeason(group.season)}
                  {...pointer}
                >
                  <span>{seasonLabel(group.season)}</span>
                  <span className="tabular-nums" style={{ marginLeft: 10, opacity: 0.78 }}>
                    {group.episodes.length}
                  </span>
                </button>
              );
            })}
          </div>

          {activeSeasonGroup ? (
            <div>
              {activeSeasonGroup.episodes.map((ep) => {
                const file = bestFile(ep.files);
                const code = formatEpisodeCode(ep.season, ep.number) || `E${ep.number}`;
                const airDateRaw = ep.airDate.trim() ? formatDate(ep.airDate) : UNKNOWN_VALUE;
                const airDateText = airDateRaw !== UNKNOWN_VALUE ? airDateRaw : null;
                const subFacts = [
                  airDateText,
                  file?.quality.trim() || null,
                  file && file.size > 0 ? formatBytes(file.size) : null,
                ]
                  .filter((v): v is string => Boolean(v))
                  .join(" · ");
                const epFailed = isFailedWord(ep.status);
                const epFailureReason = FLAVOR.features.downloads ? formatFailureReason(ep.error) : "";
                const epStatus = episodeStatusPill(ep, epFailureReason);

                return (
                  <div
                    key={`ep:${ep.id}`}
                    style={{
                      width: "100%",
                      background: "var(--color-card)",
                      border: `1px solid ${epFailed ? "rgba(255, 69, 58, 0.45)" : "var(--color-border)"}`,
                      borderRadius: "var(--radius-lg)",
                      padding: "20px 28px",
                      marginBottom: 14,
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "space-between",
                    }}
                  >
                    <div
                      className="tabular-nums"
                      style={{
                        width: 112,
                        flexShrink: 0,
                        fontSize: 24,
                        fontWeight: 700,
                        color: "var(--color-foreground)",
                        marginRight: 20,
                      }}
                    >
                      {code}
                    </div>

                    <div style={{ flex: 1, minWidth: 0, marginRight: 24 }}>
                      <div
                        style={{
                          fontSize: 25,
                          fontWeight: 600,
                          color: "var(--color-foreground)",
                          overflow: "hidden",
                          textOverflow: "ellipsis",
                          whiteSpace: "nowrap",
                        }}
                      >
                        {ep.title.trim() || `Episode ${ep.number}`}
                      </div>
                      {subFacts ? (
                        <div
                          className="tabular-nums"
                          style={{
                            marginTop: 4,
                            fontSize: 20,
                            color: "var(--color-muted-foreground)",
                          }}
                        >
                          {subFacts}
                        </div>
                      ) : null}
                      {epFailureReason ? (
                        <div
                          style={{
                            marginTop: 6,
                            fontSize: 19,
                            color: "var(--color-destructive)",
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                            whiteSpace: "nowrap",
                          }}
                        >
                          {epFailureReason}
                        </div>
                      ) : null}
                    </div>

                    <div style={{ display: "flex", alignItems: "center", flexShrink: 0 }}>
                      <TvStatusPill status={epStatus} />
                      {canChoose && (
                        <div style={{ marginLeft: 18 }}>
                          <TvButton
                            label={epFailed ? "Choose another release" : "Releases"}
                            onClick={() => setTarget({ season: ep.season, episode: ep.number })}
                          />
                        </div>
                      )}
                      {file ? (
                        <div style={{ marginLeft: 18 }}>
                          <TvButton
                            label="Play"
                            variant="primary"
                            onClick={() =>
                              onPlay({
                                kind: "episode",
                                seriesId: series.id,
                                episodeId: ep.id,
                              })
                            }
                          />
                        </div>
                      ) : null}
                    </div>
                  </div>
                );
              })}
            </div>
          ) : null}
        </section>
      ) : (
        <TvStatePanel
          tone="neutral"
          title="No episodes listed yet"
          message="Episodes for this series will appear here once synced."
        />
      )}

      {series.metadata.directors.length > 0 ||
      series.metadata.cast.length > 0 ||
      series.metadata.ratings.length > 0 ? (
        <section className="tv-panel">
          <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
            Details
          </h2>
          {series.metadata.directors.length > 0 ? (
            <div style={{ marginBottom: 12, fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                {series.metadata.directors.length === 1 ? "Creator" : "Creators"}
              </strong>
              <span>{series.metadata.directors.join(", ")}</span>
            </div>
          ) : null}
          {series.metadata.cast.length > 0 ? (
            <div style={{ marginBottom: 12, fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                Cast
              </strong>
              <span>{series.metadata.cast.slice(0, 8).join(", ")}</span>
            </div>
          ) : null}
          {series.metadata.ratings.length > 0 ? (
            <div className="tabular-nums" style={{ fontSize: 23, lineHeight: 1.45 }}>
              <strong style={{ color: "var(--color-muted-foreground)", marginRight: 14 }}>
                Ratings
              </strong>
              <span>
                {series.metadata.ratings.map((r) => `${r.source}: ${r.value}`).join(" · ")}
              </span>
            </div>
          ) : null}
        </section>
      ) : null}
    </div>
  );
}
