import type { FetchLike } from "../api/client";
import type { TargetPlatform } from "../platform/types";
import { Html5HlsEngine } from "./html5HlsEngine";
import { isTizenAvplayAvailable, TizenAvplayEngine } from "./tizenAvplayEngine";
import type { EngineCallbacks, PlaybackEngine } from "./types";

export interface CreatePlaybackEngineOptions {
  platform: TargetPlatform;
  videoElement: HTMLVideoElement | null;
  callbacks: EngineCallbacks;
  fetchFn?: FetchLike;
}

export function shouldUseTizenAvplay(platform: TargetPlatform): boolean {
  return platform === "tizen" && isTizenAvplayAvailable();
}

export function createPlaybackEngine(options: CreatePlaybackEngineOptions): PlaybackEngine {
  if (shouldUseTizenAvplay(options.platform)) {
    return new TizenAvplayEngine(options.callbacks, { fetchFn: options.fetchFn });
  }
  if (!options.videoElement) {
    throw new Error("A video element is required for HTML5/HLS playback.");
  }
  return new Html5HlsEngine(options.videoElement, options.callbacks, { fetchFn: options.fetchFn });
}
