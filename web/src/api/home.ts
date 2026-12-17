// Ported from app/src/main/java/app/constellarr/tv/core/api/HomeApi.kt.

import type { ApiClient } from "./client";
import type { LibraryPick } from "./discovery";
import { ApiError } from "./types";

export interface JellyfinHomeItem {
  id: string;
  mediaType: string;
  title: string;
  episodeTitle?: string | null;
  season?: number | null;
  episode?: number | null;
  year?: number | null;
  progress?: number | null;
  minutesLeft?: number | null;
  image: string;
  url: string;
  libraryId?: string | null;
  episodeId?: string | null;
}

export interface JellyfinRows {
  continueWatching: JellyfinHomeItem[];
  nextUp: JellyfinHomeItem[];
  error?: string | null;
}

export interface OperationalAlert {
  name: string;
  enabled: boolean;
  severity: string;
  firing: boolean;
  value: number;
  message?: string | null;
  since?: string | null;
}

const EMPTY_ROWS: JellyfinRows = { continueWatching: [], nextUp: [], error: null };

export const HomeApi = {
  watchAvailable(client: ApiClient, signal: AbortSignal) {
    return client.get<{configured: boolean}>("/ai/status", {signal});
  },

  async watchTonight(client: ApiClient, mood: string, maxMins?: number) {
    return (await client.post<{picks: LibraryPick[] | null}>("/home/watch-tonight", { mood, maxMins })).picks ?? [];
  },

  // Older servers without /home/jellyfin return 404; treat that the same as no linked Jellyfin rows.
  async getJellyfinRows(client: ApiClient, signal?: AbortSignal): Promise<JellyfinRows> {
    try {
      const res = await client.get<Partial<JellyfinRows> | null>("/home/jellyfin", { signal });
      return {
        continueWatching: res?.continueWatching ?? [],
        nextUp: res?.nextUp ?? [],
        error: res?.error ?? null,
      };
    } catch (error) {
      if (error instanceof ApiError && error.kind === "NotFound") {
        return EMPTY_ROWS;
      }
      throw error;
    }
  },

  async getAlerts(client: ApiClient, signal?: AbortSignal): Promise<OperationalAlert[]> {
    const env = await client.get<{ alerts?: OperationalAlert[] } | null>("/operations/alerts", { signal });
    return env?.alerts ?? [];
  },

  async getFiringAlerts(client: ApiClient, signal?: AbortSignal): Promise<OperationalAlert[]> {
    const alerts = await HomeApi.getAlerts(client, signal);
    return alerts.filter((a) => a.enabled && a.firing);
  },
};
