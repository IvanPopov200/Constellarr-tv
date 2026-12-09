// Ported from app/src/main/java/app/constellarr/tv/core/api/DiscoveryApi.kt.

import type { ApiClient } from "./client";

export interface DiscoveryPermissions {
  approve: boolean;
  requestsWrite: boolean;
  libraryWrite: boolean;
}

export interface ExploreCard {
  mediaType: string;
  tmdbId: number;
  imdbId?: string | null;
  title: string;
  year?: number | null;
  overview: string;
  poster: string;
  backdrop: string;
  rating: number;
  libraryId?: string | null;
  libraryStatus?: string | null;
  progress?: number | null;
  requestId?: string | null;
  requestStatus?: string | null;
}

export interface ExploreRow {
  id: string;
  title: string;
  cards: ExploreCard[];
}

export interface ExploreResponse {
  rows: ExploreRow[];
  region: string;
  permissions: DiscoveryPermissions;
}

export interface TitlePerson {
  id: number;
  name: string;
  role: string;
  photo: string;
}

export interface TitleTrailer {
  key: string;
  name: string;
  type: string;
}

export interface TitleView {
  tmdbId: number;
  card: ExploreCard;
  tagline: string;
  logo: string;
  backdrop: string;
  studio: string;
  keywords: string[];
  trailers: TitleTrailer[];
  people: TitlePerson[];
  permissions: DiscoveryPermissions;
}

export interface SearchTitle {
  imdbId: string;
  title: string;
  year: number;
  type: string;
  totalSeasons?: number | null;
  runtime: number;
  rating?: number | null;
  poster: string;
  plot: string;
}

export interface QualityProfile {
  id: string;
  name: string;
}

export interface RootFolder {
  id: string;
  path: string;
}

export interface AddOptions {
  profiles: QualityProfile[];
  roots: RootFolder[];
}

export type AddChoice =
  | {
      kind: "movie";
      profileId?: string;
      rootId?: string;
      monitored?: boolean;
      search?: boolean;
    }
  | {
      kind: "tv";
      profileId?: string;
      rootId?: string;
      monitor?: string;
      search?: boolean;
    };

const REGION_REGEX = /^[A-Za-z]{2}$/;

export const DiscoveryApi = {
  deviceRegion(localeTag?: string): string | null {
    const tag = localeTag ?? (typeof navigator !== "undefined" ? navigator.language : "");
    const parts = tag.split(/[-_]/);
    const country = parts.length >= 2 ? (parts[parts.length - 1] ?? "") : "";
    return REGION_REGEX.test(country) ? country.toUpperCase() : null;
  },

  getExplore(client: ApiClient, region?: string | null, signal?: AbortSignal): Promise<ExploreResponse> {
    return client.get<ExploreResponse>("/explore", { query: { region }, signal });
  },

  getTitleByTmdb(client: ApiClient, mediaType: string, tmdbId: number, signal?: AbortSignal): Promise<TitleView> {
    return client.get<TitleView>("/explore/title", { query: { type: mediaType, tmdb: tmdbId }, signal });
  },

  getTitleByImdb(client: ApiClient, mediaType: string, imdbId: string, signal?: AbortSignal): Promise<TitleView> {
    return client.get<TitleView>("/explore/title", { query: { type: mediaType, imdb: imdbId }, signal });
  },

  async getTitleRows(
    client: ApiClient,
    mediaType: string,
    tmdbId: number,
    signal?: AbortSignal,
  ): Promise<ExploreRow[]> {
    return (
      (await client.get<ExploreRow[] | null>("/explore/title/rows", {
        query: { type: mediaType, tmdb: tmdbId },
        signal,
      })) ?? []
    );
  },

  async searchTitles(
    client: ApiClient,
    mediaType: string,
    query: string,
    signal?: AbortSignal,
  ): Promise<SearchTitle[]> {
    const path = mediaType === "movie" ? "/movies/discover" : "/tv/discover";
    return (await client.get<SearchTitle[] | null>(path, { query: { q: query.trim() }, signal })) ?? [];
  },

  requestTitle(client: ApiClient, mediaType: string, tmdbId: number): Promise<ExploreCard> {
    return client.post<ExploreCard>("/explore", { mediaType, tmdbId, action: "request" });
  },

  // Profiles and roots require settings.read; fall back to empty lists so server defaults apply.
  async getAddOptions(client: ApiClient, mediaType: string, signal?: AbortSignal): Promise<AddOptions> {
    const configPath = mediaType === "movie" ? "/movie-config" : "/tv-config";
    const [profiles, roots] = await Promise.all([
      client
        .get<QualityProfile[] | null>("/movie-profiles", { signal })
        .then((res) => res ?? [])
        .catch(() => [] as QualityProfile[]),
      client
        .get<{ rootFolders?: RootFolder[] } | null>(configPath, { signal })
        .then((res) => res?.rootFolders ?? [])
        .catch(() => [] as RootFolder[]),
    ]);
    return { profiles, roots };
  },

  async addTitle(
    client: ApiClient,
    card: ExploreCard,
    imdbId: string,
    choice: AddChoice,
  ): Promise<string> {
    const metadata = {
      imdbId,
      title: card.title,
      year: card.year ?? 0,
      type: card.mediaType === "movie" ? "movie" : "series",
      poster: card.poster,
    };

    if (choice.kind === "movie") {
      const search = choice.search ?? true;
      const monitored = (choice.monitored ?? true) || search;
      const res = await client.post<{ id: string }>("/movies", {
        imdbId,
        metadata,
        profileId: choice.profileId ?? "",
        rootId: choice.rootId ?? "",
        monitored,
        autoDownload: monitored && search,
      });
      return res.id;
    }

    const monitor = choice.monitor ?? "all";
    const res = await client.post<{ id: string }>("/tv", {
      imdbId,
      metadata,
      profileId: choice.profileId ?? "",
      rootId: choice.rootId ?? "",
      monitored: monitor !== "none",
      monitorMode: monitor,
    });
    return res.id;
  },
};
