// Ported from app/src/main/java/app/constellarr/tv/core/api/TvApi.kt.

import type { ApiClient } from "./client";
import {
  type AutoSearchResult,
  type DeleteResult,
  type HistoryEntry,
  type MediaFile,
  normalizeTitleMetadata,
  type Release,
  type SearchResults,
  type TitleMetadata,
} from "./movies";
import {
  encodeUriComponentStrict,
  headerValue,
  type IndexerFailure,
  parseIndexerFailures,
} from "./types";

export interface Episode {
  id: string;
  seriesId: string;
  imdbId: string;
  title: string;
  season: number;
  number: number;
  airDate: string;
  rating?: number | null;
  manual: boolean;
  monitored: boolean;
  files: MediaFile[];
  lastSearchAt?: string | null;
  error: string;
  status: string;
}

export interface Series {
  id: string;
  metadata: TitleMetadata;
  monitored: boolean;
  monitorMode: string;
  autoDownload: boolean;
  profileId: string;
  rootId: string;
  tags: string[];
  addedAt: string;
  updatedAt: string;
  lastRefreshAt?: string | null;
  error: string;
  episodes: Episode[];
  status: string;
  downloaded: number;
  total: number;
  wanted: number;
  missing?: number | null;
}

// season -1 is the whole series, 0 is specials; episode 0 is the whole season.
export interface TvTarget {
  season: number;
  episode: number;
}

function tvPath(id: string, suffix = ""): string {
  return `/tv/${encodeUriComponentStrict(id)}${suffix}`;
}

export function normalizeEpisode(raw: Partial<Episode>): Episode {
  return {
    id: raw.id ?? "",
    seriesId: raw.seriesId ?? "",
    imdbId: raw.imdbId ?? "",
    title: raw.title ?? "",
    season: raw.season ?? 0,
    number: raw.number ?? 0,
    airDate: raw.airDate ?? "",
    rating: raw.rating ?? null,
    manual: raw.manual === true,
    monitored: raw.monitored === true,
    files: Array.isArray(raw.files) ? raw.files : [],
    lastSearchAt: raw.lastSearchAt ?? null,
    error: raw.error ?? "",
    status: raw.status ?? "",
  };
}

// `/tv` returns series summaries with `episodes` omitted; normalize missing arrays while
// preserving summary counts (`downloaded`, `total`, `wanted`, `missing`).
export function normalizeSeries(raw: Partial<Series>): Series {
  return {
    id: raw.id ?? "",
    metadata: normalizeTitleMetadata(raw.metadata),
    monitored: raw.monitored === true,
    monitorMode: raw.monitorMode ?? "",
    autoDownload: raw.autoDownload ?? true,
    profileId: raw.profileId ?? "",
    rootId: raw.rootId ?? "",
    tags: Array.isArray(raw.tags) ? raw.tags : [],
    addedAt: raw.addedAt ?? "",
    updatedAt: raw.updatedAt ?? "",
    lastRefreshAt: raw.lastRefreshAt ?? null,
    error: raw.error ?? "",
    episodes: Array.isArray(raw.episodes) ? raw.episodes.map(normalizeEpisode) : [],
    status: raw.status ?? "",
    downloaded: raw.downloaded ?? 0,
    total: raw.total ?? 0,
    wanted: raw.wanted ?? 0,
    missing: raw.missing ?? null,
  };
}

export const TvApi = {
  async listSeries(client: ApiClient, signal?: AbortSignal): Promise<Series[]> {
    const raw = (await client.get<Partial<Series>[] | null>("/tv", { signal })) ?? [];
    return raw.map(normalizeSeries);
  },

  async getSeries(client: ApiClient, id: string, signal?: AbortSignal): Promise<Series> {
    return normalizeSeries(await client.get<Partial<Series>>(tvPath(id), { signal }));
  },

  async setMonitored(client: ApiClient, id: string, monitored: boolean): Promise<Series> {
    const updated = await client.post<Partial<Series>[]>("/tv/bulk", { ids: [id], monitored });
    const first = updated[0];
    if (!first) {
      throw new Error("Server returned no updated series.");
    }
    return normalizeSeries(first);
  },

  async monitorSeason(
    client: ApiClient,
    seriesId: string,
    season: number,
    monitored: boolean,
  ): Promise<Series> {
    return normalizeSeries(
      await client.post<Partial<Series>>(tvPath(seriesId, "/monitor"), { season, monitored }),
    );
  },

  async monitorEpisodes(
    client: ApiClient,
    seriesId: string,
    episodeIds: string[],
    monitored: boolean,
  ): Promise<Series> {
    return normalizeSeries(
      await client.post<Partial<Series>>(tvPath(seriesId, "/monitor"), { episodeIds, monitored }),
    );
  },

  async refreshSeries(client: ApiClient, id: string): Promise<Series> {
    return normalizeSeries(await client.post<Partial<Series>>(tvPath(id, "/refresh")));
  },

  deleteSeries(client: ApiClient, id: string, deleteFiles: boolean): Promise<DeleteResult> {
    return client.delete<DeleteResult>(tvPath(id), { query: { deleteFiles } });
  },

  async searchReleases(client: ApiClient, id: string, target: TvTarget): Promise<SearchResults<Release>> {
    let failures: IndexerFailure[] = [];
    const releases =
      (await client.post<Release[] | null>(tvPath(id, "/search"), target, {
        onHeaders: (headers) => {
          failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures"));
        },
      })) ?? [];
    return { releases, failures };
  },

  async autoSearch(client: ApiClient, id: string, target: TvTarget): Promise<AutoSearchResult> {
    let failures: IndexerFailure[] = [];
    const result = await client.post<AutoSearchResult>(tvPath(id, "/search/auto"), target, {
      onHeaders: (headers) => {
        failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures"));
      },
    });
    return { ...result, failures };
  },

  grabRelease(client: ApiClient, id: string, target: TvTarget, release: Release): Promise<void> {
    return client.postVoid(tvPath(id, "/grab"), {
      season: target.season,
      episode: target.episode,
      releaseId: release.id,
      override: !release.decision.allowed,
    });
  },

  async history(client: ApiClient, id: string): Promise<HistoryEntry[]> {
    return (await client.get<HistoryEntry[] | null>(tvPath(id, "/history"))) ?? [];
  },
};
