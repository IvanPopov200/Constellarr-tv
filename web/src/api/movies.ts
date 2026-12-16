// Ported from app/src/main/java/app/constellarr/tv/core/api/MoviesApi.kt.

import type { ApiClient } from "./client";
import {
  encodeUriComponentStrict,
  headerValue,
  type IndexerFailure,
  parseIndexerFailures,
} from "./types";

export interface ExternalRating {
  source: string;
  value: string;
}

export interface TitleMetadata {
  imdbId: string;
  title: string;
  year: number;
  type: string;
  released: string;
  rating?: number | null;
  votes: number;
  runtime: number;
  directors: string[];
  cast: string[];
  genres: string[];
  languages: string[];
  countries: string[];
  certification: string;
  poster: string;
  plot: string;
  totalSeasons?: number | null;
  ratings: ExternalRating[];
}

export interface MediaFile {
  rootId: string;
  path: string;
  size: number;
  quality: string;
  score: number;
  importedAt: string;
  missing: boolean;
}

export interface Movie {
  id: string;
  metadata: TitleMetadata;
  monitored: boolean;
  autoDownload: boolean;
  profileId: string;
  rootId: string;
  tags: string[];
  collection: string;
  files: MediaFile[];
  status: string;
  addedAt: string;
  updatedAt: string;
  lastSearchAt?: string | null;
  error: string;
  jobId?: string | null;
  jobProtocol?: string | null;
  progress?: number | null;
}

export interface HistoryEntry {
  id: number;
  type: string;
  message: string;
  createdAt: string;
  episodeId?: string | null;
}

export interface ReleaseDetails {
  quality: string;
  resolution: number;
  source: string;
  codec: string;
  audio: string;
  hdr: string;
  language: string;
  group: string;
  edition: string;
  proper: boolean;
}

export interface ReleaseDecision {
  details: ReleaseDetails;
  score: number;
  rank: number;
  allowed: boolean;
  upgrade: boolean;
  reasons: string[];
}

export interface Release {
  id: string;
  title: string;
  size: number;
  published: string;
  protocol?: string | null;
  source?: string | null;
  seeders?: number | null;
  decision: ReleaseDecision;
  overridable?: boolean | null;
  pack?: boolean | null;
}

export interface SearchResults<T> {
  releases: T[];
  failures: IndexerFailure[];
}

function moviePath(id: string, suffix = ""): string {
  return `/movies/${encodeUriComponentStrict(id)}${suffix}`;
}

export function normalizeTitleMetadata(raw?: Partial<TitleMetadata> | null): TitleMetadata {
  return {
    imdbId: raw?.imdbId ?? "",
    title: raw?.title ?? "",
    year: raw?.year ?? 0,
    type: raw?.type ?? "",
    released: raw?.released ?? "",
    rating: raw?.rating ?? null,
    votes: raw?.votes ?? 0,
    runtime: raw?.runtime ?? 0,
    directors: Array.isArray(raw?.directors) ? raw.directors : [],
    cast: Array.isArray(raw?.cast) ? raw.cast : [],
    genres: Array.isArray(raw?.genres) ? raw.genres : [],
    languages: Array.isArray(raw?.languages) ? raw.languages : [],
    countries: Array.isArray(raw?.countries) ? raw.countries : [],
    certification: raw?.certification ?? "",
    poster: raw?.poster ?? "",
    plot: raw?.plot ?? "",
    totalSeasons: raw?.totalSeasons ?? null,
    ratings: Array.isArray(raw?.ratings) ? raw.ratings : [],
  };
}

export function normalizeMovie(raw: Partial<Movie>): Movie {
  return {
    id: raw.id ?? "",
    metadata: normalizeTitleMetadata(raw.metadata),
    monitored: raw.monitored === true,
    autoDownload: raw.autoDownload === true,
    profileId: raw.profileId ?? "",
    rootId: raw.rootId ?? "",
    tags: Array.isArray(raw.tags) ? raw.tags : [],
    collection: raw.collection ?? "",
    files: Array.isArray(raw.files) ? raw.files : [],
    status: raw.status ?? "",
    addedAt: raw.addedAt ?? "",
    updatedAt: raw.updatedAt ?? "",
    lastSearchAt: raw.lastSearchAt ?? null,
    error: raw.error ?? "",
    jobId: raw.jobId ?? null,
    jobProtocol: raw.jobProtocol ?? null,
    progress: raw.progress ?? null,
  };
}

export const MoviesApi = {
  async listMovies(client: ApiClient, signal?: AbortSignal): Promise<Movie[]> {
    const raw = (await client.get<Partial<Movie>[] | null>("/movies", { signal })) ?? [];
    return raw.map(normalizeMovie);
  },

  async getMovie(client: ApiClient, id: string, signal?: AbortSignal): Promise<Movie> {
    return normalizeMovie(await client.get<Partial<Movie>>(moviePath(id), { signal }));
  },

  async history(client: ApiClient, id: string): Promise<HistoryEntry[]> {
    return (await client.get<HistoryEntry[] | null>(moviePath(id, "/history"))) ?? [];
  },
};

export const MovieReleasesApi = {
  async searchReleases(client: ApiClient, id: string): Promise<SearchResults<Release>> {
    let failures: IndexerFailure[] = [];
    const releases =
      (await client.post<Release[] | null>(moviePath(id, "/search"), undefined, {
        onHeaders: (headers) => {
          failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures"));
        },
      })) ?? [];
    return { releases, failures };
  },

  grabRelease(client: ApiClient, id: string, release: Release): Promise<void> {
    return client.postVoid(moviePath(id, "/grab"), {
      releaseId: release.id,
      override: !release.decision.allowed,
    });
  },
};
