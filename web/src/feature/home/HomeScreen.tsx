import { WatchTonight } from "./WatchTonight";
import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  DownloadsApi,
  type DownloadJob,
  formatDuration,
  formatEpisodeCode,
  formatSpeed,
  HomeApi,
  isAbortError,
  type JellyfinHomeItem,
  type JellyfinRows,
  type JobLink,
  type MediaFile,
  type Movie,
  MoviesApi,
  parseIsoDate,
  patchDownloadJobs,
  patchTorrentJobs,
  Permissions,
  type PlaybackTarget,
  type Series,
  type StatusModel,
  statusForLibraryWord,
  type TorrentJob,
  type TransferPolicy,
  type TransferProgress,
  TvApi,
} from "../../api";
import { FLAVOR } from "../../config/flavor";
import type { SessionManager, SessionState } from "../../session";
import { usePointerFocusHandlers } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvHeroBanner,
  TvMediaRail,
  TvPosterCard,
  TvProgressBar,
  TvStatePanel,
  TvStatusPill,
  TvWatchCard,
} from "../../ui/TvPrimitives";

const POLL_INTERVAL_MS = 20_000;
const HOME_RECENT_LIMIT = 16;
const UNKNOWN_PROGRESS_RELOAD_COOLDOWN_MS = 3_000;

interface ActiveTransferItem {
  key: string;
  id: string;
  protocol: "usenet" | "torrent";
  title: string;
  poster: string | null;
  status: StatusModel;
  percent: number;
  bytesPerSecond: number;
  remainingSeconds: number | null;
  addedAt: string;
}

interface HomeDataState {
  jellyfinRows: JellyfinRows;
  jellyfinLoaded: boolean;
  jellyfinLoading: boolean;
  jellyfinError: string | null;
  movies: Movie[];
  series: Series[];
  liveMoviePercents: Record<string, number>;
  libraryLoaded: boolean;
  libraryLoading: boolean;
  libraryError: string | null;
  downloads: DownloadJob[];
  torrents: TorrentJob[];
  policy: TransferPolicy | null;
  downloadsLoaded: boolean;
  downloadsLoading: boolean;
  downloadsError: string | null;
}

function initialHomeDataState(): HomeDataState {
  return {
    jellyfinRows: { continueWatching: [], nextUp: [], error: null },
    jellyfinLoaded: false,
    jellyfinLoading: false,
    jellyfinError: null,
    movies: [],
    series: [],
    liveMoviePercents: {},
    libraryLoaded: false,
    libraryLoading: false,
    libraryError: null,
    downloads: [],
    torrents: [],
    policy: null,
    downloadsLoaded: false,
    downloadsLoading: false,
    downloadsError: null,
  };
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
  let winner: MediaFile | null = null;
  for (const file of usableFiles(files)) {
    if (!winner || file.score > winner.score) {
      winner = file;
    }
  }
  return winner;
}

function parseTimestamp(iso: string | null | undefined): number {
  const d = parseIsoDate(iso);
  return d ? d.getTime() : 0;
}

function jellyfinPlaybackTarget(item: JellyfinHomeItem): PlaybackTarget | null {
  const libraryId = item.libraryId?.trim();
  if (!libraryId) return null;
  if (item.mediaType === "movie") {
    return { kind: "movie", id: libraryId };
  }
  const episodeId = item.episodeId?.trim();
  if (!episodeId) return null;
  return { kind: "episode", seriesId: libraryId, episodeId };
}

function jellyfinSeriesId(item: JellyfinHomeItem): string | null {
  if (item.mediaType === "movie") return null;
  const libraryId = item.libraryId?.trim();
  return libraryId || null;
}

function jellyfinCardDetail(item: JellyfinHomeItem): string | null {
  if (item.mediaType === "movie") return null;
  const code = formatEpisodeCode(item.season, item.episode);
  const epTitle = item.episodeTitle?.trim() ?? "";
  const joined = [code, epTitle].filter((p) => p.length > 0).join(" · ");
  return joined.length > 0 ? joined : null;
}

function jellyfinRemainingText(item: JellyfinHomeItem): string | null {
  const mins = item.minutesLeft;
  if (mins == null || !Number.isFinite(mins) || mins <= 0) return null;
  return `${formatDuration(mins * 60)} left`;
}

function jellyfinWatchedPercent(item: JellyfinHomeItem): number | null {
  const val = item.progress;
  if (val == null || !Number.isFinite(val) || val <= 0) return null;
  return Math.max(0, Math.min(100, val));
}

function applyPosterFallbacks(
  items: JellyfinHomeItem[],
  movies: Movie[],
  series: Series[],
): JellyfinHomeItem[] {
  if (items.length === 0) return [];
  const moviePosters = new Map<string, string>();
  for (const m of movies) moviePosters.set(m.id, m.metadata.poster);
  const seriesPosters = new Map<string, string>();
  for (const s of series) seriesPosters.set(s.id, s.metadata.poster);

  return items.map((item) => {
    if (item.image.trim().length > 0 || !item.libraryId?.trim()) return item;
    const fallback =
      item.mediaType === "movie"
        ? moviePosters.get(item.libraryId)
        : seriesPosters.get(item.libraryId);
    return fallback && fallback.trim().length > 0 ? { ...item, image: fallback } : item;
  });
}

function formatJobLinkTitle(link: JobLink): string {
  if (link.mediaType === "music") {
    return link.artist?.trim() ? `${link.artist} – ${link.title}` : link.title;
  }
  const episodes = link.episodes;
  if (link.mediaType === "movie" || episodes.length === 0) return link.title;
  const first = episodes[0];
  const epPart =
    episodes.length === 1 && first
      ? formatEpisodeCode(first.season, first.episode)
      : `${episodes.length} episodes`;
  return `${link.title} · ${epPart}`;
}

function percentOf(done: number, total: number): number {
  if (total <= 0) return 0;
  return Math.floor(Math.max(0, Math.min(100, (done / total) * 100)));
}

function sentenceCase(value: string): string {
  if (!value) return value;
  return value.charAt(0).toUpperCase() + value.slice(1);
}

function usenetActiveStatus(job: DownloadJob, percent: number, held: boolean): StatusModel | null {
  if (held && (job.status === "queued" || job.status === "downloading")) {
    return { label: "Held", tone: "neutral" };
  }
  switch (job.status) {
    case "queued":
      return { label: "Queued", tone: "neutral" };
    case "downloading":
      return { label: `Downloading ${Math.floor(percent)}%`, tone: "signal", live: true };
    case "paused":
      return job.pauseReason === "manual"
        ? { label: "Paused by you", tone: "neutral" }
        : { label: "Paused", tone: "neutral" };
    case "verifying":
    case "repairing":
    case "extracting":
      return { label: sentenceCase(job.status), tone: "signal", live: true };
    case "completed":
      return job.link?.import === "pending"
        ? { label: "Importing", tone: "signal", live: true }
        : null;
    default:
      return null;
  }
}

function torrentActiveStatus(
  torrent: TorrentJob,
  percent: number,
  held: boolean,
): StatusModel | null {
  const processing = torrent.processing?.state;
  if (processing === "pending" || processing === "running") {
    return { label: "Extracting", tone: "signal", live: true };
  }
  if (processing === "failed") return null;
  if (held && (torrent.status === "queued" || torrent.status === "downloading")) {
    return { label: "Held", tone: "neutral" };
  }
  switch (torrent.status) {
    case "queued":
      return { label: "Queued", tone: "neutral" };
    case "metadata":
      return { label: "Finding metadata", tone: "signal", live: true };
    case "checking":
      return { label: "Checking", tone: "signal", live: true };
    case "downloading":
      return { label: `Downloading ${Math.floor(percent)}%`, tone: "signal", live: true };
    case "paused":
      return { label: "Paused", tone: "neutral" };
    case "seeding":
    case "completed":
      return torrent.link?.import === "pending"
        ? { label: "Importing", tone: "signal", live: true }
        : null;
    default:
      return null;
  }
}

function buildActiveTransfers(
  jobs: DownloadJob[],
  torrents: TorrentJob[],
  policyHeld: boolean,
): ActiveTransferItem[] {
  const items: ActiveTransferItem[] = [];
  for (const job of jobs) {
    const pct =
      job.bytesTotal > 0
        ? percentOf(job.bytesDone, job.bytesTotal)
        : percentOf(job.segmentsDone, job.segmentsTotal);
    const status = usenetActiveStatus(job, pct, policyHeld);
    if (!status) continue;
    const speed = job.status === "downloading" && !policyHeld ? job.bytesPerSecond : 0;
    const leftBytes = Math.max(0, job.bytesTotal - job.bytesDone);
    const remaining = speed > 0 && leftBytes > 0 ? leftBytes / speed : null;
    items.push({
      key: `usenet:${job.id}`,
      id: job.id,
      protocol: "usenet",
      title: job.link ? formatJobLinkTitle(job.link) : job.title.trim() || "Transfer",
      poster: job.link?.poster ?? null,
      status,
      percent: status.label === "Importing" ? 100 : pct,
      bytesPerSecond: speed,
      remainingSeconds: remaining,
      addedAt: job.createdAt,
    });
  }
  for (const torrent of torrents) {
    const pct =
      torrent.bytesTotal > 0
        ? percentOf(torrent.bytesDone, torrent.bytesTotal)
        : percentOf(torrent.piecesDone, torrent.piecesTotal);
    const status = torrentActiveStatus(torrent, pct, policyHeld);
    if (!status) continue;
    const moving = torrent.status === "downloading" && !policyHeld;
    const fallbackTitle = torrent.title?.trim() || torrent.name.trim() || torrent.infoHash;
    items.push({
      key: `torrent:${torrent.id}`,
      id: torrent.id,
      protocol: "torrent",
      title: torrent.link ? formatJobLinkTitle(torrent.link) : fallbackTitle,
      poster: torrent.link?.poster ?? null,
      status,
      percent: status.label === "Importing" ? 100 : pct,
      bytesPerSecond: moving ? torrent.downloadRate : 0,
      remainingSeconds: moving && torrent.etaSeconds > 0 ? torrent.etaSeconds : null,
      addedAt: torrent.addedAt,
    });
  }

  return items.sort((a, b) => {
    const diff = parseTimestamp(a.addedAt) - parseTimestamp(b.addedAt);
    return diff !== 0 ? diff : a.key.localeCompare(b.key);
  });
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

function cardStatusForMovie(
  movie: Movie,
  livePercent: number | null,
): StatusModel | null {
  const hasFile = usableFiles(movie.files).length > 0;
  if (!FLAVOR.features.downloads) {
    return hasFile ? null : { label: "Unavailable", tone: "faint" };
  }
  if (movie.status === "available" && movie.monitored) return null;
  if (hasFile && movie.status === "downloaded") return null;
  return statusForLibraryWord(movie.status, {
    progress: livePercent ?? movie.progress,
    error: movie.error,
    releaseDate: movie.metadata.released,
  });
}

function cardStatusForSeries(show: Series): StatusModel | null {
  const hasPlayable = show.downloaded > 0 || show.episodes.some((ep) => usableFiles(ep.files).length > 0);
  if (!FLAVOR.features.downloads) {
    return hasPlayable ? null : { label: "Unavailable", tone: "faint" };
  }
  if (show.status === "available" && show.monitored && (show.missing ?? 0) === 0 && show.wanted === 0) {
    return null;
  }
  if (show.downloaded > 0 && show.downloaded >= show.total && show.wanted === 0 && show.monitored) {
    return null;
  }
  return statusForLibraryWord(show.status || (show.monitored ? "missing" : "unmonitored"), {
    error: show.error,
    releaseDate: show.metadata.released,
  });
}

function CompactTransferCard({
  transfer,
  serverUrl,
  token,
  defaultFocus,
  onClick,
}: {
  transfer: ActiveTransferItem;
  serverUrl: string;
  token: string;
  defaultFocus?: boolean;
  onClick: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  const figures =
    transfer.bytesPerSecond > 0
      ? [
          formatSpeed(transfer.bytesPerSecond),
          transfer.remainingSeconds != null
            ? `${formatDuration(transfer.remainingSeconds)} left`
            : null,
        ]
          .filter((v): v is string => Boolean(v))
          .join(" · ")
      : "";

  return (
    <button
      type="button"
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      onClick={onClick}
      className="tv-row-item"
      style={{
        width: 480,
        marginBottom: 0,
        padding: "20px 22px",
        display: "flex",
        flexDirection: "column",
        alignItems: "stretch",
      }}
      {...pointer}
    >
      <div style={{ display: "flex", alignItems: "center", width: "100%" }}>
        <div
          style={{
            width: 60,
            height: 90,
            borderRadius: "var(--radius-sm)",
            overflow: "hidden",
            background: "var(--color-raised)",
            border: "1px solid var(--color-border-strong)",
            flexShrink: 0,
            marginRight: 18,
          }}
        >
          <TvImage
            serverUrl={serverUrl}
            token={token}
            src={transfer.poster}
            alt={transfer.title}
            pixelWidth={160}
            className="tv-poster-card__img"
          />
        </div>
        <div style={{ flex: 1, minWidth: 0 }}>
          <div
            style={{
              fontSize: 23,
              fontWeight: 600,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
            }}
          >
            {transfer.title}
          </div>
          <div style={{ marginTop: 8 }}>
            <TvStatusPill status={transfer.status} />
          </div>
          {figures ? (
            <div
              className="tabular-nums"
              style={{
                marginTop: 8,
                fontSize: 19,
                color: "var(--color-muted-foreground)",
                overflow: "hidden",
                textOverflow: "ellipsis",
                whiteSpace: "nowrap",
              }}
            >
              {figures}
            </div>
          ) : null}
        </div>
      </div>
      <div style={{ marginTop: 14, width: "100%" }}>
        <TvProgressBar percent={transfer.percent} tone="signal" />
      </div>
    </button>
  );
}

export function HomeScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onPlay: (target: PlaybackTarget) => void;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onNavigateLibrary: () => void;
  onNavigateExplore?: () => void;
  onNavigateDownloads?: () => void;
}): JSX.Element {
  const {
    signedIn,
    session,
    onPlay,
    onOpenMovie,
    onOpenSeries,
    onNavigateLibrary,
    onNavigateExplore,
    onNavigateDownloads,
  } = props;

  const canReadLibrary = useMemo(
    () =>
      signedIn.user !== null &&
      (session.can(Permissions.LIBRARY_READ) ||
        signedIn.user.permissions.includes(Permissions.LIBRARY_READ)),
    [session, signedIn.user],
  );
  const canReadDownloads = useMemo(
    () =>
      FLAVOR.features.downloads &&
      signedIn.user !== null &&
      (session.can(Permissions.DOWNLOADS_READ) ||
        signedIn.user.permissions.includes(Permissions.DOWNLOADS_READ)),
    [session, signedIn.user],
  );
  const hasAnySection = canReadLibrary || canReadDownloads;

  const showAlerts = FLAVOR.features.downloads && session.can(Permissions.MONITORING_READ);
  const [alerts, setAlerts] = useState<string[]>([]);
  useEffect(() => {
    if (!showAlerts) return;
    const controller = new AbortController();
    const refresh = () => {
      void HomeApi.getFiringAlerts(signedIn.api, controller.signal).then(result => {
        if (!controller.signal.aborted) setAlerts(result.map(alert => alert.message || alert.name));
      }, () => { if (!controller.signal.aborted) setAlerts([]); });
    };
    refresh();
    const unsubscribe = session.subscribeEvents(event => {
      if (event.type === "resync" || (event.type === "topicChanged" && event.topic === "alerts")) refresh();
    });
    const timer = window.setInterval(() => { if (!session.sseConnected) refresh(); }, 30000);
    return () => { controller.abort(); unsubscribe(); window.clearInterval(timer); };
  }, [session, showAlerts, signedIn.api]);

  const [data, setData] = useState<HomeDataState>(() => initialHomeDataState());
  const [sseConnected, setSseConnected] = useState<boolean>(() => session.sseConnected);

  const mountedRef = useRef(true);
  const dataRef = useRef<HomeDataState>(data);
  dataRef.current = data;
  const lastUnknownReloadRef = useRef(0);
  const connectionKey = `${signedIn.connection.serverUrl}|${signedIn.connection.token}`;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setData(initialHomeDataState());
  }, [connectionKey]);

  useEffect(() => {
    setSseConnected(session.sseConnected);
    return session.subscribeSse(setSseConnected);
  }, [session]);

  const loadJellyfin = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!canReadLibrary) return;
      if (!silent) {
        setData((prev) => ({ ...prev, jellyfinLoading: true, jellyfinError: null }));
      }
      try {
        const rows = await HomeApi.getJellyfinRows(signedIn.api, signal);
        if (!mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          jellyfinRows: rows,
          jellyfinLoaded: true,
          jellyfinLoading: false,
          jellyfinError: null,
        }));
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          jellyfinLoading: false,
          jellyfinError: describeError(err),
        }));
      }
    },
    [canReadLibrary, signedIn.api],
  );

  const loadLibrary = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!canReadLibrary) return;
      if (!silent) {
        setData((prev) => ({ ...prev, libraryLoading: true, libraryError: null }));
      }
      try {
        const [movies, series] = await Promise.all([
          MoviesApi.listMovies(signedIn.api, signal),
          TvApi.listSeries(signedIn.api, signal),
        ]);
        if (!mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          movies,
          series,
          libraryLoaded: true,
          libraryLoading: false,
          libraryError: null,
        }));
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          libraryLoading: false,
          libraryError: describeError(err),
        }));
      }
    },
    [canReadLibrary, signedIn.api],
  );

  const loadDownloads = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      if (!FLAVOR.features.downloads || !canReadDownloads) return;
      if (!silent) {
        setData((prev) => ({ ...prev, downloadsLoading: true, downloadsError: null }));
      }
      try {
        const [jobs, torrents, policy] = await Promise.all([
          DownloadsApi.listDownloads(signedIn.api, DownloadsApi.HISTORY_LIMIT, signal),
          DownloadsApi.listTorrents(signedIn.api, signal),
          DownloadsApi.getPolicy(signedIn.api, signal).catch(() => null),
        ]);
        if (!mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          downloads: jobs,
          torrents,
          policy,
          downloadsLoaded: true,
          downloadsLoading: false,
          downloadsError: null,
        }));
      } catch (err) {
        if (isAbortError(err) || !mountedRef.current || signal?.aborted) return;
        setData((prev) => ({
          ...prev,
          downloadsLoading: false,
          downloadsError: describeError(err),
        }));
      }
    },
    [canReadDownloads, signedIn.api],
  );

  const loadAll = useCallback(
    async (silent: boolean, signal?: AbortSignal) => {
      const tasks: Array<Promise<void>> = [];
      if (canReadLibrary) {
        tasks.push(loadJellyfin(silent, signal));
        tasks.push(loadLibrary(silent, signal));
      }
      if (canReadDownloads) {
        tasks.push(loadDownloads(silent, signal));
      }
      await Promise.all(tasks);
    },
    [canReadDownloads, canReadLibrary, loadDownloads, loadJellyfin, loadLibrary],
  );

  useEffect(() => {
    if (signedIn.user === null || !hasAnySection) return;
    const controller = new AbortController();
    void loadAll(false, controller.signal);
    return () => controller.abort();
  }, [connectionKey, hasAnySection, loadAll, signedIn.user]);

  useEffect(() => {
    if (signedIn.user === null || !hasAnySection) return;
    return session.subscribeEvents((event) => {
      if (event.type === "progress") {
        if (!FLAVOR.features.downloads) return;
        const snapshot = dataRef.current;
        const topic = event.transfer.topic.toLowerCase();
        let shouldReloadDownloads = false;

        if (canReadDownloads) {
          if (topic === "downloads" || topic === "usenet") {
            shouldReloadDownloads = patchDownloadJobs(snapshot.downloads, event.transfer) === null;
          } else if (topic === "torrents" || topic === "torrent") {
            shouldReloadDownloads = patchTorrentJobs(snapshot.torrents, event.transfer) === null;
          } else {
            shouldReloadDownloads =
              patchDownloadJobs(snapshot.downloads, event.transfer) === null &&
              patchTorrentJobs(snapshot.torrents, event.transfer) === null;
          }
        }

        setData((prev) => {
          const updatedPercents = FLAVOR.features.downloads
            ? patchMovieProgressMap(prev.liveMoviePercents, prev.movies, event.transfer)
            : prev.liveMoviePercents;
          if (!canReadDownloads) {
            return updatedPercents === prev.liveMoviePercents
              ? prev
              : { ...prev, liveMoviePercents: updatedPercents };
          }
          let nextDownloads = prev.downloads;
          let nextTorrents = prev.torrents;

          if (topic === "downloads" || topic === "usenet") {
            const patched = patchDownloadJobs(prev.downloads, event.transfer);
            if (patched) nextDownloads = patched;
          } else if (topic === "torrents" || topic === "torrent") {
            const patched = patchTorrentJobs(prev.torrents, event.transfer);
            if (patched) nextTorrents = patched;
          } else {
            const patchedDl = patchDownloadJobs(prev.downloads, event.transfer);
            const patchedTor = patchTorrentJobs(prev.torrents, event.transfer);
            if (patchedDl) nextDownloads = patchedDl;
            else if (patchedTor) nextTorrents = patchedTor;
          }
          return {
            ...prev,
            downloads: nextDownloads,
            torrents: nextTorrents,
            liveMoviePercents: updatedPercents,
          };
        });

        if (shouldReloadDownloads && canReadDownloads) {
          const now = Date.now();
          if (now - lastUnknownReloadRef.current >= UNKNOWN_PROGRESS_RELOAD_COOLDOWN_MS) {
            lastUnknownReloadRef.current = now;
            void loadDownloads(true);
          }
        }
        return;
      }

      if (event.type === "topicChanged") {
        if (event.topic === "movies" || event.topic === "tv") {
          void loadLibrary(true);
          void loadJellyfin(true);
        } else if (event.topic === "downloads" || event.topic === "torrents") {
          if (canReadDownloads) void loadDownloads(true);
          if (canReadLibrary) void loadLibrary(true);
        }
        return;
      }

      if (event.type === "resync") {
        void loadAll(true);
      }
    });
  }, [
    canReadDownloads,
    canReadLibrary,
    hasAnySection,
    loadAll,
    loadDownloads,
    loadJellyfin,
    loadLibrary,
    session,
    signedIn.user,
  ]);

  useEffect(() => {
    if (sseConnected || signedIn.user === null || !hasAnySection) return;
    const timer = window.setInterval(() => {
      void loadAll(true);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [hasAnySection, loadAll, signedIn.user, sseConnected]);

  const continueWatching = useMemo(
    () => applyPosterFallbacks(data.jellyfinRows.continueWatching, data.movies, data.series),
    [data.jellyfinRows.continueWatching, data.movies, data.series],
  );
  const nextUp = useMemo(
    () => applyPosterFallbacks(data.jellyfinRows.nextUp, data.movies, data.series),
    [data.jellyfinRows.nextUp, data.movies, data.series],
  );

  const recentMovies = useMemo(() => {
    return [...data.movies]
      .sort((a, b) => {
        const diff = parseTimestamp(b.addedAt) - parseTimestamp(a.addedAt);
        return diff !== 0 ? diff : a.id.localeCompare(b.id);
      })
      .slice(0, HOME_RECENT_LIMIT);
  }, [data.movies]);

  const recentSeries = useMemo(() => {
    return [...data.series]
      .sort((a, b) => {
        const diff = parseTimestamp(b.addedAt) - parseTimestamp(a.addedAt);
        return diff !== 0 ? diff : a.id.localeCompare(b.id);
      })
      .slice(0, HOME_RECENT_LIMIT);
  }, [data.series]);

  const activeTransfers = useMemo(() => {
    if (!FLAVOR.features.downloads || !canReadDownloads) return [];
    return buildActiveTransfers(
      data.downloads,
      data.torrents,
      data.policy?.effective.paused === true,
    );
  }, [canReadDownloads, data.downloads, data.policy, data.torrents]);

  const featuredPlayableMovie = useMemo(
    () => recentMovies.find((m) => usableFiles(m.files).length > 0) ?? null,
    [recentMovies],
  );

  const hasAnyContent =
    continueWatching.length > 0 ||
    nextUp.length > 0 ||
    recentMovies.length > 0 ||
    recentSeries.length > 0 ||
    activeTransfers.length > 0;

  const anyLoading =
    (canReadLibrary && (data.jellyfinLoading || data.libraryLoading)) ||
    (canReadDownloads && data.downloadsLoading);
  const anyLoaded =
    (canReadLibrary && (data.jellyfinLoaded || data.libraryLoaded)) ||
    (canReadDownloads && data.downloadsLoaded);
  const firstError =
    (canReadLibrary ? data.libraryError ?? data.jellyfinError : null) ??
    (canReadDownloads ? data.downloadsError : null);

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
    return (
      <TvStatePanel
        tone="loading"
        title="Connecting to server…"
        message="Checking your account and loading Home."
      />
    );
  }

  if (!hasAnySection) {
    return (
      <TvStatePanel
        tone="neutral"
        title="No Home access"
        message={
          FLAVOR.features.downloads
            ? "Your account does not have permission to view the library or downloads. Ask an administrator to check your role."
            : "Your account does not have permission to view the library. Ask an administrator to check your role."
        }
      />
    );
  }

  if (!hasAnyContent && anyLoading && !anyLoaded) {
    return (
      <TvStatePanel
        tone="loading"
        title="Loading Home…"
        message="Fetching your watch queue and library."
      />
    );
  }

  if (!hasAnyContent && firstError) {
    return (
      <TvStatePanel
        tone="error"
        title="Could not load Home"
        message={firstError}
        actionLabel="Retry"
        onAction={() => {
          void loadAll(false);
        }}
      />
    );
  }

  if (!hasAnyContent && !anyLoading) {
    return (
      <TvStatePanel
        tone="neutral"
        title="Nothing here yet"
        message="Titles in your library or watch history in Jellyfin will appear here."
        actionLabel={
          FLAVOR.features.explore && onNavigateExplore && canReadLibrary
            ? "Explore titles"
            : canReadLibrary
              ? "Open Library"
              : undefined
        }
        onAction={
          FLAVOR.features.explore && onNavigateExplore && canReadLibrary
            ? onNavigateExplore
            : canReadLibrary
              ? onNavigateLibrary
              : undefined
        }
      />
    );
  }

  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;

  const openJellyfinItem = (item: JellyfinHomeItem) => {
    const target = jellyfinPlaybackTarget(item);
    if (target) {
      onPlay(target);
      return;
    }
    const seriesId = jellyfinSeriesId(item);
    if (seriesId) {
      onOpenSeries(seriesId);
      return;
    }
    if (item.mediaType === "movie" && item.libraryId?.trim()) {
      onOpenMovie(item.libraryId.trim());
    }
  };

  const renderHero = (): JSX.Element | null => {
    const cwFirst = continueWatching[0];
    if (cwFirst) {
      const target = jellyfinPlaybackTarget(cwFirst);
      const seriesId = jellyfinSeriesId(cwFirst);
      const movie = cwFirst.mediaType === "movie" ? data.movies.find(m => m.id === cwFirst.libraryId) : null;
      const series = seriesId ? data.series.find(s => s.id === seriesId) : null;
      const metadata = movie?.metadata ?? series?.metadata;
      const files = movie?.files ?? series?.episodes.find(ep => ep.id === cwFirst.episodeId)?.files ?? [];
      const subtitle = [
        jellyfinCardDetail(cwFirst),
        jellyfinRemainingText(cwFirst),
        metadata?.rating ? "★ " + metadata.rating.toFixed(1) : null,
        bestFile(files)?.quality || null,
        cwFirst.year && cwFirst.year > 0 ? String(cwFirst.year) : null,
      ]
        .filter((v): v is string => Boolean(v))
        .join(" · ");

      const matchedPlot = metadata?.plot;

      return (
        <TvHeroBanner
          eyebrow="Continue watching"
          title={cwFirst.title.trim() || "Untitled"}
          subtitle={subtitle || null}
          overview={matchedPlot && matchedPlot.trim().length > 0 ? matchedPlot : null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={cwFirst.image}
          primaryAction={{
            label: target ? "Resume" : seriesId ? "Open series" : "Browse library",
            defaultFocus: true,
            onClick: () => {
              if (target) onPlay(target);
              else if (seriesId) onOpenSeries(seriesId);
              else onNavigateLibrary();
            },
          }}
          secondaryAction={
            cwFirst.libraryId?.trim()
              ? {
                  label: "Details",
                  onClick: () => {
                    const id = cwFirst.libraryId!.trim();
                    if (cwFirst.mediaType === "movie") onOpenMovie(id);
                    else onOpenSeries(id);
                  },
                }
              : { label: "Browse library", onClick: onNavigateLibrary }
          }
        />
      );
    }

    const nextFirst = nextUp[0];
    if (nextFirst) {
      const target = jellyfinPlaybackTarget(nextFirst);
      const seriesId = jellyfinSeriesId(nextFirst);
      const series = data.series.find(s => s.id === seriesId);
      const subtitle = [
        jellyfinCardDetail(nextFirst),
        series?.metadata.rating ? "★ " + series.metadata.rating.toFixed(1) : null,
        bestFile(series?.episodes.find(ep => ep.id === nextFirst.episodeId)?.files ?? [])?.quality || null,
        nextFirst.year && nextFirst.year > 0 ? String(nextFirst.year) : null,
      ]
        .filter((v): v is string => Boolean(v))
        .join(" · ");
      const matchedPlot = series?.metadata.plot;

      return (
        <TvHeroBanner
          eyebrow="Next up"
          title={nextFirst.title.trim() || "Untitled"}
          subtitle={subtitle || null}
          overview={matchedPlot && matchedPlot.trim().length > 0 ? matchedPlot : null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={nextFirst.image}
          primaryAction={{
            label: target ? "Play next" : seriesId ? "Open series" : "Browse library",
            defaultFocus: true,
            onClick: () => {
              if (target) onPlay(target);
              else if (seriesId) onOpenSeries(seriesId);
              else onNavigateLibrary();
            },
          }}
          secondaryAction={
            seriesId
              ? { label: "Open series", onClick: () => onOpenSeries(seriesId) }
              : { label: "Browse library", onClick: onNavigateLibrary }
          }
        />
      );
    }

    if (featuredPlayableMovie) {
      const file = bestFile(featuredPlayableMovie.files);
      const subtitle = [
        featuredPlayableMovie.metadata.year > 0
          ? String(featuredPlayableMovie.metadata.year)
          : null,
        featuredPlayableMovie.metadata.runtime > 0
          ? formatDuration(featuredPlayableMovie.metadata.runtime * 60)
          : null,
        featuredPlayableMovie.metadata.certification.trim() || null,
        featuredPlayableMovie.metadata.rating ? "★ " + featuredPlayableMovie.metadata.rating.toFixed(1) : null,
        file?.quality.trim() || null,
      ]
        .filter((v): v is string => Boolean(v))
        .join(" · ");

      return (
        <TvHeroBanner
          eyebrow="Recently added"
          title={featuredPlayableMovie.metadata.title.trim() || "Untitled"}
          subtitle={subtitle || null}
          overview={featuredPlayableMovie.metadata.plot.trim() || null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={featuredPlayableMovie.metadata.poster}
          primaryAction={{
            label: "Play",
            defaultFocus: true,
            onClick: () => onPlay({ kind: "movie", id: featuredPlayableMovie.id }),
          }}
          secondaryAction={{
            label: "Details",
            onClick: () => onOpenMovie(featuredPlayableMovie.id),
          }}
        />
      );
    }

    const firstMovie = recentMovies[0];
    if (firstMovie) {
      return (
        <TvHeroBanner
          eyebrow="Recently added"
          title={firstMovie.metadata.title.trim() || "Untitled"}
          subtitle={firstMovie.metadata.year > 0 ? `${firstMovie.metadata.year} · Movie` : "Movie"}
          overview={firstMovie.metadata.plot.trim() || null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={firstMovie.metadata.poster}
          primaryAction={{
            label: "Open movie",
            defaultFocus: true,
            onClick: () => onOpenMovie(firstMovie.id),
          }}
          secondaryAction={{ label: "Browse library", onClick: onNavigateLibrary }}
        />
      );
    }

    const firstSeries = recentSeries[0];
    if (firstSeries) {
      return (
        <TvHeroBanner
          eyebrow="Recently added"
          title={firstSeries.metadata.title.trim() || "Untitled"}
          subtitle={
            firstSeries.metadata.year > 0 ? `${firstSeries.metadata.year} · TV Series` : "TV Series"
          }
          overview={firstSeries.metadata.plot.trim() || null}
          serverUrl={serverUrl}
          token={token}
          backdropUrl={firstSeries.metadata.poster}
          primaryAction={{
            label: "Open series",
            defaultFocus: true,
            onClick: () => onOpenSeries(firstSeries.id),
          }}
          secondaryAction={{ label: "Browse library", onClick: onNavigateLibrary }}
        />
      );
    }

    return null;
  };

  const heroElement = renderHero();

  return (
    <div style={{ paddingBottom: 40 }}>
      {heroElement}

      {showAlerts && alerts.slice(0, 3).map((alert, index) => (
        <p key={index} role="alert" className="tv-page-subtitle">{alert} · Check System health in the main app.</p>
      ))}
      {canReadLibrary && (featuredPlayableMovie || data.series.some(show => show.downloaded > 0)) && (
        <WatchTonight signedIn={signedIn} onOpenMovie={onOpenMovie} onOpenSeries={onOpenSeries} />
      )}

      {continueWatching.length > 0 ? (
        <TvMediaRail title="Continue watching">
          {continueWatching.map((item) => {
            const subtitle =
              jellyfinCardDetail(item) ??
              (item.year && item.year > 0 ? String(item.year) : item.mediaType === "movie" ? "Movie" : "Episode");
            const detail = jellyfinRemainingText(item) ?? "In progress";
            return (
              <TvWatchCard
                key={`cw:${item.id}`}
                title={item.title.trim() || "Untitled"}
                subtitle={subtitle}
                detail={detail}
                serverUrl={serverUrl}
                token={token}
                imageUrl={item.image}
                progress={jellyfinWatchedPercent(item)}
                onClick={() => openJellyfinItem(item)}
              />
            );
          })}
        </TvMediaRail>
      ) : null}

      {nextUp.length > 0 ? (
        <TvMediaRail title="Next up">
          {nextUp.map((item) => {
            const target = jellyfinPlaybackTarget(item);
            const subtitle = jellyfinCardDetail(item);
            const detail = target
              ? "Ready to play"
              : jellyfinSeriesId(item)
                ? "Open series"
                : null;
            return (
              <TvWatchCard
                key={`next:${item.id}`}
                title={item.title.trim() || "Untitled"}
                subtitle={subtitle}
                detail={detail}
                serverUrl={serverUrl}
                token={token}
                imageUrl={item.image}
                progress={null}
                onClick={() => openJellyfinItem(item)}
              />
            );
          })}
        </TvMediaRail>
      ) : null}

      {FLAVOR.features.downloads && canReadDownloads && activeTransfers.length > 0 ? (
        <TvMediaRail
          title="Active downloads"
          actionLabel={onNavigateDownloads ? "All downloads" : undefined}
          onAction={onNavigateDownloads}
        >
          {activeTransfers.map((transfer, index) => (
            <CompactTransferCard
              key={transfer.key}
              transfer={transfer}
              serverUrl={serverUrl}
              token={token}
              defaultFocus={heroElement === null && index === 0}
              onClick={() => {
                onNavigateDownloads?.();
              }}
            />
          ))}
        </TvMediaRail>
      ) : null}

      {recentMovies.length > 0 ? (
        <TvMediaRail title="Recently added movies" actionLabel="Library" onAction={onNavigateLibrary}>
          {recentMovies.map((movie) => {
            const livePct =
              FLAVOR.features.downloads && movie.jobId
                ? (data.liveMoviePercents[movie.jobId] ?? movie.progress ?? null)
                : null;
            const ratingBadge =
              movie.metadata.rating != null && movie.metadata.rating > 0
                ? movie.metadata.rating.toFixed(1)
                : null;
            return (
              <TvPosterCard
                key={`movie:${movie.id}`}
                title={movie.metadata.title.trim() || "Untitled"}
                subtitle={movie.metadata.year > 0 ? String(movie.metadata.year) : "Movie"}
                serverUrl={serverUrl}
                token={token}
                posterUrl={movie.metadata.poster}
                status={cardStatusForMovie(movie, livePct)}
                progress={
                  FLAVOR.features.downloads && movie.status === "downloading" ? livePct : null
                }
                badge={ratingBadge}
                onClick={() => onOpenMovie(movie.id)}
              />
            );
          })}
        </TvMediaRail>
      ) : null}

      {recentSeries.length > 0 ? (
        <TvMediaRail title="Recently added TV" actionLabel="Library" onAction={onNavigateLibrary}>
          {recentSeries.map((show) => {
            const ratingBadge =
              show.metadata.rating != null && show.metadata.rating > 0
                ? show.metadata.rating.toFixed(1)
                : null;
            return (
              <TvPosterCard
                key={`tv:${show.id}`}
                title={show.metadata.title.trim() || "Untitled"}
                subtitle={show.metadata.year > 0 ? String(show.metadata.year) : "TV Series"}
                serverUrl={serverUrl}
                token={token}
                posterUrl={show.metadata.poster}
                status={cardStatusForSeries(show)}
                badge={ratingBadge}
                onClick={() => onOpenSeries(show.id)}
              />
            );
          })}
        </TvMediaRail>
      ) : null}

      {firstError ? (
        <div
          role="alert"
          className="tv-panel"
          style={{
            borderColor: "rgba(255, 69, 58, 0.45)",
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
          }}
        >
          <div style={{ flex: 1, minWidth: 0, marginRight: 28 }}>
            <div style={{ fontSize: 25, fontWeight: 700, color: "var(--color-destructive)" }}>
              Some sections could not be loaded
            </div>
            <div style={{ marginTop: 6, fontSize: 22, color: "var(--color-muted-foreground)" }}>
              {firstError}
            </div>
          </div>
          <TvButton
            label="Retry"
            variant="secondary"
            onClick={() => {
              void loadAll(false);
            }}
          />
        </div>
      ) : null}
    </div>
  );
}
