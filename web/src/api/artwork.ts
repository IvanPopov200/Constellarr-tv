// Ported from app/src/main/java/app/constellarr/tv/core/ui/ArtworkUrl.kt,
// plus a bounded LRU Blob URL cache for authenticated /api/v1/... artwork on web.

import type { FetchLike } from "./client";

export const LARGEST_THUMBNAIL_PX = 384;

export interface ArtworkRequest {
  uri: string;
  headers: Record<string, string>;
}

// Server artwork ("/api/v1/...") carries auth and caps local thumbnails at 384px;
// TMDB proxy paths above 384px request the original TMDB size. External http(s) URLs carry no credentials.
export function resolveArtwork(
  serverUrl: string,
  token: string,
  src: string | null | undefined,
  pixelWidth: number,
): ArtworkRequest | null {
  const trimmedSrc = src?.trim() ?? "";
  if (trimmedSrc.length === 0) return null;

  if (trimmedSrc.startsWith("/api/v1/")) {
    const baseUrl = serverUrl.trim().replace(/\/+$/, "");
    if (baseUrl.length === 0) return null;
    const apiPath = trimmedSrc.slice("/api/v1".length);
    const targetWidth = Math.max(1, Math.floor(pixelWidth));
    const uri =
      apiPath.startsWith("/tmdb-image/") && targetWidth > LARGEST_THUMBNAIL_PX
        ? `${baseUrl}${trimmedSrc}`
        : `${baseUrl}${trimmedSrc}${trimmedSrc.includes("?") ? "&" : "?"}w=${Math.min(LARGEST_THUMBNAIL_PX, targetWidth)}`;
    const headers: Record<string, string> =
      token.trim().length > 0 ? { Authorization: `Bearer ${token}` } : {};
    return { uri, headers };
  }

  if (/^https?:\/\//i.test(trimmedSrc)) {
    return { uri: trimmedSrc, headers: {} };
  }
  return null;
}

/**
 * Fetches authenticated artwork with redirect: "manual" and stores bounded object URLs so
 * <img> elements can display Bearer-protected Constellarr thumbnails without leaking tokens
 * in URLs or unbounded memory growth on Smart TVs.
 */
export class ArtworkBlobCache {
  private readonly maxEntries: number;
  private readonly fetchFn: FetchLike;
  private readonly entries = new Map<string, string>();
  private readonly inflight = new Map<string, Promise<string | null>>();

  constructor(options: { maxEntries?: number; fetchFn?: FetchLike } = {}) {
    this.maxEntries = options.maxEntries ?? 120;
    this.fetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init));
  }

  async resolveUrl(request: ArtworkRequest, signal?: AbortSignal): Promise<string | null> {
    if (Object.keys(request.headers).length === 0) {
      return request.uri;
    }

    const existing = this.entries.get(request.uri);
    if (existing) {
      // Refresh LRU position.
      this.entries.delete(request.uri);
      this.entries.set(request.uri, existing);
      return existing;
    }

    const pending = this.inflight.get(request.uri);
    if (pending) return pending;

    const task = (async () => {
      try {
        const get = () => this.fetchFn(request.uri, {
          method: "GET",
          headers: request.headers,
          credentials: "omit",
          redirect: "manual",
          signal,
        });
        let res = await get();
        if (res.status >= 502 && res.status <= 504 && !res.headers.has("Retry-After") && !signal?.aborted) {
          res = await get();
        }
        if (res.type === "opaqueredirect" || res.status < 200 || res.status > 299) {
          return null;
        }
        const blob = await res.blob();
        const objectUrl = URL.createObjectURL(blob);
        this.put(request.uri, objectUrl);
        return objectUrl;
      } catch {
        return null;
      } finally {
        this.inflight.delete(request.uri);
      }
    })();

    this.inflight.set(request.uri, task);
    return task;
  }

  clear(): void {
    for (const objectUrl of this.entries.values()) {
      URL.revokeObjectURL(objectUrl);
    }
    this.entries.clear();
    this.inflight.clear();
  }

  private put(key: string, objectUrl: string): void {
    const prev = this.entries.get(key);
    if (prev) {
      URL.revokeObjectURL(prev);
      this.entries.delete(key);
    }
    this.entries.set(key, objectUrl);
    while (this.entries.size > this.maxEntries) {
      const oldestKey = this.entries.keys().next().value;
      if (oldestKey === undefined) break;
      const oldestUrl = this.entries.get(oldestKey);
      this.entries.delete(oldestKey);
      if (oldestUrl) URL.revokeObjectURL(oldestUrl);
    }
  }
}
