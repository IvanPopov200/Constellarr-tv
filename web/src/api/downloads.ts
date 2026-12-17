// Ported from app/src/main/java/app/constellarr/tv/core/api/DownloadsApi.kt.

import type { ApiClient } from "./client";
import type { TransferProgress } from "./events";
import { formatEpisodeCode } from "./formatters";
import type { TvTarget } from "./tv";
import { encodeUriComponentStrict } from "./types";

export interface OutputFile {
  name: string;
  size: number;
  url: string;
}

export interface EpisodeRef {
  season: number;
  episode: number;
}

export interface JobLink {
  mediaType: string;
  libraryId: string;
  title: string;
  artist?: string | null;
  year?: number | null;
  poster?: string | null;
  episodes: EpisodeRef[];
  import: string;
}

export interface DownloadJob {
  id: string;
  protocol: string;
  releaseId: string;
  title: string;
  status: string;
  pauseReason?: string | null;
  bytesDone: number;
  bytesTotal: number;
  segmentsDone: number;
  segmentsTotal: number;
  missingSegments: number;
  bytesPerSecond: number;
  createdAt: string;
  updatedAt: string;
  finishedAt?: string | null;
  error?: string | null;
  files: OutputFile[];
  link?: JobLink | null;
  replaced: boolean;
}

export interface TorrentFile {
  name: string;
  size: number;
  done: number;
  url?: string | null;
}

export interface TorrentProcessing {
  state: string;
  error?: string | null;
}

export interface TorrentJob {
  id: string;
  infoHash: string;
  name: string;
  title?: string | null;
  releaseId?: string | null;
  source: string;
  status: string;
  private: boolean;
  bytesDone: number;
  bytesTotal: number;
  uploaded: number;
  downloadRate: number;
  uploadRate: number;
  ratio: number;
  peers: number;
  seeds: number;
  piecesDone: number;
  piecesTotal: number;
  etaSeconds: number;
  seedRatioLimit: number;
  seedTimeLimitMinutes: number;
  seedRule: string;
  seedingElapsedSeconds: number;
  addedAt: string;
  updatedAt: string;
  completedAt?: string | null;
  error?: string | null;
  files: TorrentFile[];
  processing?: TorrentProcessing | null;
  link?: JobLink | null;
}

export interface TorrentPeer {
  address: string;
  client?: string | null;
  direction: string;
  progress: number;
}

export interface TorrentDetail {
  job: TorrentJob;
  peers: TorrentPeer[];
  extracted: TorrentFile[];
}

export interface TransferPolicy {
  config: { paused: boolean };
  effective: {
    paused: boolean;
    reason: string;
    limitBytesPerSecond: number;
    nextChange?: string | null;
    held: boolean;
  };
}

export interface DownloadStorage {
  directory: string;
  freeBytes: number;
  totalBytes: number;
  usedBytes: number;
  reserveBytes: number;
  retentionHours: number;
  hold?: string | null;
}

export interface SubtitleJob {
  kind: string;
  language: string;
  progress: number;
  status: string;
}

export interface ReleasePickerRequest {
  libraryId: string;
  label: string;
  tvTarget?: TvTarget;
}

const RETRY_SUFFIX_REGEX = /;\s*retry the download$/i;
const MISSING_NO_PAR2_REGEX = /missing segment\(s\) and no PAR2/i;
const MISSING_PAR2_FAILED_REGEX = /missing segment\(s\) and PAR2 recovery could not repair/i;
const DAMAGED_BLOCKS_EXCEED_REGEX = /damaged blocks exceed/i;
const TOO_MANY_MISSING_REGEX = /too many missing articles|release is unavailable/i;
const RELEASE_REJECTED_REGEX = /release rejected by user/i;

export function formatFailureReason(error?: string | null): string {
  const trimmed = (error ?? "").trim().replace(RETRY_SUFFIX_REGEX, "");
  if (trimmed.length === 0) return "";
  if (MISSING_NO_PAR2_REGEX.test(trimmed)) {
    return "Some articles are missing and the release has no repair data.";
  }
  if (MISSING_PAR2_FAILED_REGEX.test(trimmed)) {
    return "Some articles are missing and repair could not rebuild them.";
  }
  if (DAMAGED_BLOCKS_EXCEED_REGEX.test(trimmed)) {
    return "Too many articles are missing for PAR2 repair to rebuild this release.";
  }
  if (TOO_MANY_MISSING_REGEX.test(trimmed)) {
    return "This release is missing or incomplete on the configured Usenet servers.";
  }
  if (RELEASE_REJECTED_REGEX.test(trimmed)) {
    return "Release rejected and blocklisted.";
  }
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
}

export function releasePickerRequestFor(link?: JobLink | null): ReleasePickerRequest | null {
  if (!link || link.libraryId.trim().length === 0) return null;
  if (link.mediaType === "movie") {
    return {
      libraryId: link.libraryId,
      label: link.title.trim() || "Movie",
    };
  }
  if (link.mediaType === "tv" || link.mediaType === "series") {
    const episodes = link.episodes ?? [];
    const seasons = Array.from(new Set(episodes.map((ep) => ep.season)));
    let tvTarget: TvTarget;
    if (episodes.length === 1) {
      tvTarget = { season: episodes[0]!.season, episode: episodes[0]!.episode };
    } else if (seasons.length === 1) {
      tvTarget = { season: seasons[0]!, episode: 0 };
    } else {
      tvTarget = { season: -1, episode: 0 };
    }
    const baseTitle = link.title.trim() || "Series";
    const label =
      tvTarget.episode > 0
        ? `${baseTitle} · ${formatEpisodeCode(tvTarget.season, tvTarget.episode)}`
        : tvTarget.season >= 0
          ? `${baseTitle} · ${tvTarget.season === 0 ? "Specials" : `Season ${tvTarget.season}`}`
          : baseTitle;
    return {
      libraryId: link.libraryId,
      label,
      tvTarget,
    };
  }
  return null;
}

function doneBytesForPercent(total: number, percent: number): number {
  const clamped = Math.round((total * percent) / 100);
  return Math.max(0, Math.min(total, clamped));
}

// Returns null when the transfer is unknown or has no size yet so callers can trigger a full reload.
export function patchDownloadJobs(jobs: DownloadJob[], progress: TransferProgress): DownloadJob[] | null {
  const index = jobs.findIndex((item) => item.id === progress.id);
  if (index < 0) return null;
  const current = jobs[index]!;
  if (current.bytesTotal <= 0) return null;
  const updated: DownloadJob = {
    ...current,
    bytesDone: doneBytesForPercent(current.bytesTotal, progress.percent),
    bytesPerSecond: progress.bytesPerSecond,
  };
  const copy = jobs.slice();
  copy[index] = updated;
  return copy;
}

export function patchTorrentJobs(torrents: TorrentJob[], progress: TransferProgress): TorrentJob[] | null {
  const index = torrents.findIndex((item) => item.id === progress.id);
  if (index < 0) return null;
  const current = torrents[index]!;
  if (current.bytesTotal <= 0) return null;
  const updated: TorrentJob = {
    ...current,
    bytesDone: doneBytesForPercent(current.bytesTotal, progress.percent),
    downloadRate: progress.bytesPerSecond,
    etaSeconds: progress.remainingSeconds,
  };
  const copy = torrents.slice();
  copy[index] = updated;
  return copy;
}

function torrentPath(id: string): string {
  return `/torrents/${encodeUriComponentStrict(id)}`;
}

function normalizeJobLink(raw?: Partial<JobLink> | null): JobLink | null {
  if (!raw) return null;
  return {
    mediaType: raw.mediaType ?? "",
    libraryId: raw.libraryId ?? "",
    title: raw.title ?? "",
    artist: raw.artist ?? null,
    year: raw.year ?? null,
    poster: raw.poster ?? null,
    episodes: Array.isArray(raw.episodes) ? raw.episodes : [],
    import: raw.import ?? "pending",
  };
}

function normalizeDownloadJob(raw: Partial<DownloadJob>): DownloadJob {
  return {
    id: raw.id ?? "",
    protocol: raw.protocol ?? "usenet",
    releaseId: raw.releaseId ?? "",
    title: raw.title ?? "",
    status: raw.status ?? "",
    pauseReason: raw.pauseReason ?? null,
    bytesDone: raw.bytesDone ?? 0,
    bytesTotal: raw.bytesTotal ?? 0,
    segmentsDone: raw.segmentsDone ?? 0,
    segmentsTotal: raw.segmentsTotal ?? 0,
    missingSegments: raw.missingSegments ?? 0,
    bytesPerSecond: raw.bytesPerSecond ?? 0,
    createdAt: raw.createdAt ?? "",
    updatedAt: raw.updatedAt ?? "",
    finishedAt: raw.finishedAt ?? null,
    error: raw.error ?? null,
    files: Array.isArray(raw.files) ? raw.files : [],
    link: normalizeJobLink(raw.link),
    replaced: raw.replaced === true,
  };
}

function normalizeTorrentJob(raw: Partial<TorrentJob>): TorrentJob {
  return {
    id: raw.id ?? "",
    infoHash: raw.infoHash ?? "",
    name: raw.name ?? "",
    title: raw.title ?? null,
    releaseId: raw.releaseId ?? null,
    source: raw.source ?? "",
    status: raw.status ?? "",
    private: raw.private === true,
    bytesDone: raw.bytesDone ?? 0,
    bytesTotal: raw.bytesTotal ?? 0,
    uploaded: raw.uploaded ?? 0,
    downloadRate: raw.downloadRate ?? 0,
    uploadRate: raw.uploadRate ?? 0,
    ratio: raw.ratio ?? 0,
    peers: raw.peers ?? 0,
    seeds: raw.seeds ?? 0,
    piecesDone: raw.piecesDone ?? 0,
    piecesTotal: raw.piecesTotal ?? 0,
    etaSeconds: raw.etaSeconds ?? 0,
    seedRatioLimit: raw.seedRatioLimit ?? 0,
    seedTimeLimitMinutes: raw.seedTimeLimitMinutes ?? 0,
    seedRule: raw.seedRule ?? "",
    seedingElapsedSeconds: raw.seedingElapsedSeconds ?? 0,
    addedAt: raw.addedAt ?? "",
    updatedAt: raw.updatedAt ?? "",
    completedAt: raw.completedAt ?? null,
    error: raw.error ?? null,
    files: Array.isArray(raw.files) ? raw.files : [],
    processing: raw.processing ?? null,
    link: normalizeJobLink(raw.link),
  };
}

export const DownloadsApi = {
  HISTORY_LIMIT: 25,

  async listDownloads(
    client: ApiClient,
    limit = 25,
    signal?: AbortSignal,
  ): Promise<DownloadJob[]> {
    const raw =
      (await client.get<Partial<DownloadJob>[] | null>("/downloads", {
        query: { protocol: "usenet", limit },
        signal,
      })) ?? [];
    return raw.map(normalizeDownloadJob);
  },

  // Joins library JobLink from /downloads?protocol=torrent because /torrents omits it.
  async listTorrents(client: ApiClient, signal?: AbortSignal): Promise<TorrentJob[]> {
    const [envelope, grabbed] = await Promise.all([
      client.get<{ jobs?: Partial<TorrentJob>[] } | null>("/torrents", { signal }),
      client
        .get<Partial<DownloadJob>[] | null>("/downloads", {
          query: { protocol: "torrent", limit: 100 },
          signal,
        })
        .then((res) => (res ?? []).map(normalizeDownloadJob)),
    ]);
    const jobs = (envelope?.jobs ?? []).map(normalizeTorrentJob);
    const links = new Map<string, JobLink>();
    for (const item of grabbed) {
      if (item.link) links.set(item.id, item.link);
    }
    return jobs.map((item) => {
      const link = links.get(item.id);
      return link ? { ...item, link } : item;
    });
  },

  getTorrent(client: ApiClient, id: string, signal?: AbortSignal): Promise<TorrentDetail> {
    return client.get<TorrentDetail>(torrentPath(id), { signal });
  },

  getPolicy(client: ApiClient, signal?: AbortSignal): Promise<TransferPolicy> {
    return client.get<TransferPolicy>("/downloads/policy", { signal });
  },

  getStorage(client: ApiClient, signal?: AbortSignal): Promise<DownloadStorage> {
    return client.get<DownloadStorage>("/downloads/storage", { signal });
  },

  async activeSubtitles(client: ApiClient, signal: AbortSignal) {
    return (await client.get<SubtitleJob[] | null>("/subtitles/jobs", { query: { active: 1, limit: 3 }, signal })) ?? [];
  },
};
