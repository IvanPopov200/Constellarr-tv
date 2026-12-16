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
  genres?: string[];
  requestSeasons?: number[];
  libraryStatus?: string | null;
  progress?: number | null;
  requestId?: string | null;
  requestStatus?: string | null;
}

export function canRequestTitle(card: ExploreCard): boolean {
  return card.libraryStatus !== "available" &&
    (!card.requestId || Boolean(card.requestSeasons?.length) || ["rejected", "cancelled"].includes(card.requestStatus ?? ""));
}

// Keep the request action reachable for catalogued titles that have no files yet.
export function libraryShortcut(card: ExploreCard, canRequest: boolean) {
  return canRequest && canRequestTitle(card) ? undefined : card.libraryId?.trim();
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
  seasons?: { number: number; name: string }[] | null;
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

export interface Pick {
  mediaType: "movie" | "tv";
  title: string;
  year?: number;
  poster: string;
  reason: string;
  rating?: number;
}

export type LibraryPick = Pick & { libraryId: string };
export type Candidate = Pick & {
  tmdbId?: number; verified: boolean; accepted: boolean; dismissed?: boolean;
  backdrop?: string; genres?: string[];
};
export interface Tailored {
  aiConfigured: boolean;
  refreshing: boolean;
  recommendation: { candidates: Candidate[] | null } | null;
}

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

  acquire(client: ApiClient, card: ExploreCard, manual: boolean, seasons: number[]) {
    return client.post<ExploreCard>("/explore", {
      mediaType: card.mediaType, tmdbId: card.tmdbId,
      action: manual ? "add" : "request",
      search: manual ? "manual" : undefined,
      seasons: !manual && card.mediaType === "tv" && seasons.length ? [...seasons].sort((a, b) => a - b) : undefined,
    });
  },

  async search(client: ApiClient, q: string, signal: AbortSignal) {
    return (await client.get<{ cards: ExploreCard[] | null }>("/explore/search", {query: { q }, signal})).cards ?? [];
  },

  tailored(client: ApiClient, signal: AbortSignal) {
    return client.get<Tailored>("/explore/tailored", {signal});
  },
};
