// Persisted TV playback preferences stored in app-isolated localStorage.

export interface TvPreferences {
  /** Allow Jellyfin Direct Stream / remux (video copied bit-for-bit; audio or container converted). */
  allowDirectStreamRemux: boolean;
  /** Decode Blu-ray PGS bitmap subtitles in a client worker canvas instead of server burn-in. */
  allowClientPgsSubtitles: boolean;
  /** Automatically allow server video transcoding when TV hardware cannot decode the video codec. */
  autoVideoTranscode: boolean;
}

const PREFS_KEY = "constellarr.tv.preferences.v1";

export const DEFAULT_TV_PREFERENCES: TvPreferences = {
  allowDirectStreamRemux: true,
  allowClientPgsSubtitles: true,
  autoVideoTranscode: false,
};

export function loadTvPreferences(): TvPreferences {
  if (typeof window === "undefined") return { ...DEFAULT_TV_PREFERENCES };
  try {
    const raw = window.localStorage.getItem(PREFS_KEY);
    if (!raw) return { ...DEFAULT_TV_PREFERENCES };
    const parsed = JSON.parse(raw) as Partial<TvPreferences>;
    return {
      allowDirectStreamRemux:
        typeof parsed.allowDirectStreamRemux === "boolean"
          ? parsed.allowDirectStreamRemux
          : DEFAULT_TV_PREFERENCES.allowDirectStreamRemux,
      allowClientPgsSubtitles:
        typeof parsed.allowClientPgsSubtitles === "boolean"
          ? parsed.allowClientPgsSubtitles
          : DEFAULT_TV_PREFERENCES.allowClientPgsSubtitles,
      autoVideoTranscode:
        typeof parsed.autoVideoTranscode === "boolean"
          ? parsed.autoVideoTranscode
          : DEFAULT_TV_PREFERENCES.autoVideoTranscode,
    };
  } catch {
    return { ...DEFAULT_TV_PREFERENCES };
  }
}

export function saveTvPreferences(prefs: TvPreferences): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(PREFS_KEY, JSON.stringify(prefs));
  } catch {
    // Ignore quota/storage errors on restricted environments.
  }
}
