import type { FetchLike } from "../api/client";
import type { ExternalSubtitle } from "../api/playback";
import { redactStreamUrls } from "../api/types";
import { isSrtCodec, SubtitleController } from "./subtitles";
import type {
  AudioTrackInfo,
  EngineCallbacks,
  LoadMediaOptions,
  PlaybackEngine,
  SubtitleTrackInfo,
} from "./types";

export type TizenAvplayState = "NONE" | "IDLE" | "READY" | "PLAYING" | "PAUSED";

export interface TizenAvplayTrackInfo {
  type: "VIDEO" | "AUDIO" | "TEXT" | string;
  index: number;
  extra_info?: string;
}

export interface TizenAvplayListener {
  onbufferingstart?: () => void;
  onbufferingprogress?: (percent: number) => void;
  onbufferingcomplete?: () => void;
  oncurrentplaytime?: (currentTimeMs: number) => void;
  onstreamcompleted?: () => void;
  onevent?: (eventType: string, eventData: string) => void;
  onerror?: (eventType: string) => void;
  onsubtitlechange?: (durationMs: number, text: string, data3?: unknown, data4?: unknown) => void;
}

export interface TizenAvplayApi {
  open(url: string): void;
  close(): void;
  prepareAsync(onSuccess: () => void, onError?: (err: unknown) => void): void;
  play(): void;
  pause(): void;
  stop(): void;
  seekTo(milliseconds: number, onSuccess?: () => void, onError?: (err: unknown) => void): void;
  setDisplayRect(x: number, y: number, width: number, height: number): void;
  setDisplayMethod?(displayMode: string): void;
  setListener(listener: TizenAvplayListener): void;
  getState?(): TizenAvplayState;
  getDuration(): number;
  getCurrentTime?(): number;
  getTotalTrackInfo(): TizenAvplayTrackInfo[];
  getCurrentStreamInfo?(): TizenAvplayTrackInfo[];
  setSelectTrack(type: "AUDIO" | "TEXT" | "VIDEO", trackIndex: number): void;
  setExternalSubtitlePath?(path: string): void;
  setSilentSubtitle?(silent: boolean): void;
}

interface TizenAvplayWindow extends Window {
  webapis?: {
    avplay?: TizenAvplayApi;
  };
}

function getAvplay(): TizenAvplayApi | null {
  if (typeof window === "undefined") return null;
  const avplay = (window as TizenAvplayWindow).webapis?.avplay;
  return avplay && typeof avplay.open === "function" ? avplay : null;
}

export function isTizenAvplayAvailable(): boolean {
  return getAvplay() !== null;
}

function parseExtraInfo(raw?: string): Record<string, string> {
  if (!raw || !raw.trim()) return {};
  try {
    const parsed: unknown = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      const out: Record<string, string> = {};
      for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
        if (typeof v === "string" || typeof v === "number") {
          out[k] = String(v);
        }
      }
      return out;
    }
  } catch {
    // Ignore malformed Tizen track metadata JSON.
  }
  return {};
}

function cleanNativeSubtitleText(raw: string): string | null {
  const cleaned = raw
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<[^>]+>/g, "")
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n")
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => line.length > 0)
    .join("\n")
    .trim();
  return cleaned.length > 0 ? cleaned : null;
}

function isValidAvplayState(value: unknown): value is TizenAvplayState {
  return (
    value === "NONE" ||
    value === "IDLE" ||
    value === "READY" ||
    value === "PLAYING" ||
    value === "PAUSED"
  );
}

export class TizenAvplayEngine implements PlaybackEngine {
  readonly kind = "tizen-avplay" as const;

  private readonly callbacks: EngineCallbacks;
  private readonly subtitleController: SubtitleController;

  private state: TizenAvplayState = "NONE";
  private destroyed = false;
  private loadGeneration = 0;

  private currentPositionSeconds = 0;
  private durationSeconds = 0;
  private pendingStartSeconds = 0;

  private externalSubtitles: ExternalSubtitle[] = [];
  private nativeAudioTracks: Array<{ index: number; label: string; language?: string }> = [];
  private nativeSubtitleTracks: Array<{ index: number; label: string; codec: string }> = [];
  private selectedAudioIndex: number | null = null;
  private selectedSubtitleId: string | null = null;
  private usingNativeSubtitleOutput = false;

  private deferredAudioTrackIndex: number | null = null;
  private deferredNativeSubTrackIndex: number | null = null;

  private avplaySubtitleText: string | null = null;
  private avplaySubtitleEndSeconds = 0;

  constructor(callbacks: EngineCallbacks, options: { fetchFn?: FetchLike } = {}) {
    this.callbacks = callbacks;
    this.subtitleController = new SubtitleController({ fetchFn: options.fetchFn });
  }

  getState(): TizenAvplayState {
    return this.state;
  }

  load(sourceUrl: string, options: LoadMediaOptions): void {
    if (this.destroyed) return;
    const avplay = getAvplay();
    if (!avplay) {
      this.callbacks.onError("Samsung Tizen AVPlay API is not available on this device.");
      return;
    }

    const generation = ++this.loadGeneration;
    this.subtitleController.clear();
    this.externalSubtitles = [...options.externalSubtitles];
    this.nativeAudioTracks = [];
    this.nativeSubtitleTracks = [];
    this.selectedAudioIndex = null;
    this.selectedSubtitleId = null;
    this.usingNativeSubtitleOutput = false;
    this.deferredAudioTrackIndex = null;
    this.deferredNativeSubTrackIndex = null;
    this.avplaySubtitleText = null;
    this.avplaySubtitleEndSeconds = 0;
    this.currentPositionSeconds = 0;
    this.durationSeconds = 0;
    this.pendingStartSeconds =
      Number.isFinite(options.startPositionSeconds) && options.startPositionSeconds > 0
        ? options.startPositionSeconds
        : 0;

    this.callbacks.onBufferingChange(true);

    try {
      this.resetToNone(avplay);
      avplay.open(sourceUrl);
      this.state = "IDLE";

      avplay.setDisplayRect(0, 0, 1920, 1080);
      try {
        avplay.setDisplayMethod?.("PLAYER_DISPLAY_MODE_LETTER_BOX");
      } catch {
        // Optional display method may not exist on all firmware versions.
      }

      avplay.setListener({
        onbufferingstart: () => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          this.callbacks.onBufferingChange(true);
        },
        onbufferingcomplete: () => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          this.callbacks.onBufferingChange(false);
        },
        oncurrentplaytime: (currentTimeMs: number) => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          const seconds = Number.isFinite(currentTimeMs) && currentTimeMs >= 0 ? currentTimeMs / 1000 : 0;
          this.currentPositionSeconds = seconds;
          if (this.avplaySubtitleText && seconds > this.avplaySubtitleEndSeconds) {
            this.avplaySubtitleText = null;
          }
          this.callbacks.onTimeUpdate(seconds, this.durationSeconds);
        },
        onstreamcompleted: () => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          this.safeStop(avplay);
          this.callbacks.onEnded();
        },
        onerror: (eventType: string) => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          const message = eventType ? `Tizen AVPlay error (${eventType}).` : "Tizen AVPlay playback error.";
          this.callbacks.onError(redactStreamUrls(message));
        },
        onsubtitlechange: (durationMs: number, text: string) => {
          if (this.destroyed || this.loadGeneration !== generation || !this.usingNativeSubtitleOutput) {
            return;
          }
          const cleaned = cleanNativeSubtitleText(text ?? "");
          this.avplaySubtitleText = cleaned;
          this.avplaySubtitleEndSeconds =
            cleaned && Number.isFinite(durationMs) && durationMs > 0
              ? this.currentPositionSeconds + durationMs / 1000
              : cleaned
                ? Number.POSITIVE_INFINITY
                : 0;
        },
      });

      this.emitTracks();

      avplay.prepareAsync(
        () => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          this.state = "READY";
          try {
            const rawDurationMs = avplay.getDuration();
            this.durationSeconds =
              Number.isFinite(rawDurationMs) && rawDurationMs > 0 ? rawDurationMs / 1000 : 0;
          } catch {
            this.durationSeconds = 0;
          }

          this.readNativeTracks(avplay);
          this.callbacks.onReady(this.durationSeconds);
          this.emitTracks();

          try {
            avplay.setSilentSubtitle?.(true);
          } catch {
            // Optional API.
          }

          const startTarget = this.pendingStartSeconds;
          this.pendingStartSeconds = 0;
          if (startTarget > 0) {
            const clamped =
              this.durationSeconds > 1
                ? Math.max(0, Math.min(startTarget, this.durationSeconds - 1))
                : startTarget;
            const startAfterSeek = () => {
              if (this.destroyed || this.loadGeneration !== generation) return;
              this.currentPositionSeconds = clamped;
              this.play();
            };
            try {
              avplay.seekTo(Math.round(clamped * 1000), startAfterSeek, startAfterSeek);
            } catch {
              startAfterSeek();
            }
          } else {
            this.play();
          }
        },
        (err: unknown) => {
          if (this.destroyed || this.loadGeneration !== generation) return;
          const msg = err instanceof Error ? err.message : String(err ?? "Failed to prepare stream.");
          this.callbacks.onError(redactStreamUrls(msg));
        },
      );
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Failed to initialize Tizen AVPlay.";
      this.callbacks.onError(redactStreamUrls(msg));
    }
  }

  play(): void {
    if (this.destroyed) return;
    if (this.state !== "READY" && this.state !== "PAUSED") return;
    const avplay = getAvplay();
    if (!avplay) return;
    try {
      avplay.play();
      this.state = "PLAYING";
      this.callbacks.onBufferingChange(false);
      this.callbacks.onPausedChange(false);
      this.applyDeferredTrackSelections(avplay);
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Could not start AVPlay playback.";
      this.callbacks.onError(redactStreamUrls(msg));
    }
  }

  pause(): void {
    if (this.destroyed) return;
    if (this.state !== "PLAYING") return;
    const avplay = getAvplay();
    if (!avplay) return;
    try {
      avplay.pause();
      this.state = "PAUSED";
      this.callbacks.onPausedChange(true);
    } catch {
      // Ignore pause state races.
    }
  }

  togglePlayPause(): void {
    if (this.destroyed) return;
    if (this.state === "PLAYING") {
      this.pause();
    } else if (this.state === "PAUSED" || this.state === "READY") {
      this.play();
    }
  }

  seekTo(seconds: number): void {
    if (this.destroyed || !Number.isFinite(seconds)) return;
    const clamped =
      this.durationSeconds > 1
        ? Math.max(0, Math.min(seconds, this.durationSeconds - 1))
        : Math.max(0, seconds);

    if (this.state === "IDLE") {
      this.pendingStartSeconds = clamped;
      return;
    }
    if (this.state !== "READY" && this.state !== "PLAYING" && this.state !== "PAUSED") {
      return;
    }

    const avplay = getAvplay();
    if (!avplay) return;
    try {
      this.currentPositionSeconds = clamped;
      this.avplaySubtitleText = null;
      this.callbacks.onTimeUpdate(clamped, this.durationSeconds);
      avplay.seekTo(
        Math.round(clamped * 1000),
        () => {
          if (!this.destroyed) {
            this.callbacks.onBufferingChange(false);
          }
        },
        () => {
          // Seek error is non-fatal; playback continues from the closest keyframe.
        },
      );
    } catch {
      // Ignore transient seek rejections during buffering.
    }
  }

  seekBy(deltaSeconds: number): void {
    if (this.destroyed || !Number.isFinite(deltaSeconds)) return;
    this.seekTo(this.currentPositionSeconds + deltaSeconds);
  }

  selectAudioTrack(id: string): void {
    if (this.destroyed || !id.startsWith("tizen-audio:")) return;
    const index = Number(id.slice("tizen-audio:".length));
    if (!Number.isInteger(index)) return;

    this.selectedAudioIndex = index;
    const avplay = getAvplay();
    if (avplay && (this.state === "PLAYING" || this.state === "PAUSED")) {
      try {
        avplay.setSelectTrack("AUDIO", index);
      } catch {
        // Ignore firmware track switch failures.
      }
      this.deferredAudioTrackIndex = null;
    } else {
      this.deferredAudioTrackIndex = index;
    }
    this.emitTracks();
  }

  selectSubtitleTrack(id: string | null): void {
    if (this.destroyed) return;
    const avplay = getAvplay();

    if (!id || id === "off") {
      this.selectedSubtitleId = null;
      this.usingNativeSubtitleOutput = false;
      this.deferredNativeSubTrackIndex = null;
      this.avplaySubtitleText = null;
      this.subtitleController.clear();
      if (avplay && this.state !== "NONE") {
        try {
          avplay.setSilentSubtitle?.(true);
        } catch {
          // Ignore optional API failure.
        }
      }
      this.emitTracks();
      return;
    }

    if (id.startsWith("tizen-sub:")) {
      const index = Number(id.slice("tizen-sub:".length));
      if (!Number.isInteger(index)) return;
      this.subtitleController.clear();
      this.selectedSubtitleId = id;
      this.usingNativeSubtitleOutput = true;
      this.avplaySubtitleText = null;

      if (avplay && (this.state === "PLAYING" || this.state === "PAUSED")) {
        try {
          avplay.setSilentSubtitle?.(false);
          avplay.setSelectTrack("TEXT", index);
        } catch {
          // Ignore track selection failures.
        }
        this.deferredNativeSubTrackIndex = null;
      } else {
        this.deferredNativeSubTrackIndex = index;
      }
      this.emitTracks();
      return;
    }

    if (id.startsWith("ext:")) {
      const targetIndex = Number(id.slice("ext:".length));
      const matched = this.externalSubtitles.find((s) => s.index === targetIndex);
      if (!matched) return;

      this.selectedSubtitleId = id;
      this.deferredNativeSubTrackIndex = null;
      this.avplaySubtitleText = null;

      // Use native AVPlay external subtitle API for SRT when supported; use SubtitleController
      // (text/canvas overlay) for ASS/SSA, VTT, and PGS bitmaps or as fallback.
      if (
        isSrtCodec(matched.codec) &&
        avplay &&
        typeof avplay.setExternalSubtitlePath === "function" &&
        this.state !== "NONE"
      ) {
        try {
          this.subtitleController.clear();
          avplay.setExternalSubtitlePath(matched.uri);
          avplay.setSilentSubtitle?.(false);
          this.usingNativeSubtitleOutput = true;
          this.emitTracks();
          return;
        } catch {
          // Fall back to client-side SubtitleController if AVPlay rejects the external path.
        }
      }

      this.usingNativeSubtitleOutput = false;
      if (avplay && this.state !== "NONE") {
        try {
          avplay.setSilentSubtitle?.(true);
        } catch {
          // Ignore optional API error.
        }
      }
      this.emitTracks();
      void this.subtitleController
        .loadExternal(matched)
        .then(() => {
          if (
            !this.destroyed &&
            this.selectedSubtitleId === id &&
            (this.state === "PLAYING" || this.state === "PAUSED")
          ) {
            this.callbacks.onTimeUpdate(this.currentPositionSeconds, this.durationSeconds);
          }
        })
        .catch(() => {
          // Subtitle fetch failures should never interrupt video playback.
        });
    }
  }

  get supportsSubtitleDelay(): boolean {
    return this.selectedSubtitleId !== null && !this.usingNativeSubtitleOutput;
  }

  getActiveSubtitleText(positionSeconds: number): string | null {
    if (this.destroyed || !this.selectedSubtitleId) return null;
    if (this.usingNativeSubtitleOutput) {
      if (this.avplaySubtitleText && positionSeconds <= this.avplaySubtitleEndSeconds) {
        return this.avplaySubtitleText;
      }
      return null;
    }
    return this.subtitleController.getActiveText(positionSeconds);
  }

  renderSubtitleCanvas(canvas: HTMLCanvasElement, positionSeconds: number): void {
    if (this.destroyed) return;
    if (this.usingNativeSubtitleOutput) {
      this.subtitleController.renderCanvas(canvas, -1);
      return;
    }
    this.subtitleController.renderCanvas(canvas, positionSeconds);
  }

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    this.loadGeneration += 1;
    this.subtitleController.destroy();
    const avplay = getAvplay();
    if (avplay) {
      this.resetToNone(avplay);
    } else {
      this.state = "NONE";
    }
  }

  private safeStop(avplay: TizenAvplayApi): void {
    if (this.state === "READY" || this.state === "PLAYING" || this.state === "PAUSED") {
      try {
        avplay.stop();
      } catch {
        // Ignore stop errors during teardown.
      }
      this.state = "IDLE";
    }
  }

  private resetToNone(avplay: TizenAvplayApi): void {
    let observed: TizenAvplayState = this.state;
    if (typeof avplay.getState === "function") {
      try {
        const reported = avplay.getState();
        if (isValidAvplayState(reported)) {
          observed = reported;
        }
      } catch {
        // Fall back to tracked state.
      }
    }

    if (observed === "READY" || observed === "PLAYING" || observed === "PAUSED") {
      try {
        avplay.stop();
      } catch {
        // Ignore stop errors.
      }
      observed = "IDLE";
    }

    if (observed !== "NONE" || this.state !== "NONE") {
      try {
        avplay.close();
      } catch {
        // Ignore close errors.
      }
    }
    this.state = "NONE";
  }

  private applyDeferredTrackSelections(avplay: TizenAvplayApi): void {
    if (this.state !== "PLAYING" && this.state !== "PAUSED") return;
    if (this.deferredAudioTrackIndex !== null) {
      const idx = this.deferredAudioTrackIndex;
      this.deferredAudioTrackIndex = null;
      try {
        avplay.setSelectTrack("AUDIO", idx);
      } catch {
        // Ignore deferred track errors.
      }
    }
    if (this.deferredNativeSubTrackIndex !== null) {
      const idx = this.deferredNativeSubTrackIndex;
      this.deferredNativeSubTrackIndex = null;
      try {
        avplay.setSilentSubtitle?.(false);
        avplay.setSelectTrack("TEXT", idx);
      } catch {
        // Ignore deferred track errors.
      }
    }
  }

  private readNativeTracks(avplay: TizenAvplayApi): void {
    if (this.state !== "READY" && this.state !== "PLAYING" && this.state !== "PAUSED") return;
    let totalTracks: TizenAvplayTrackInfo[] = [];
    try {
      totalTracks = avplay.getTotalTrackInfo() ?? [];
    } catch {
      totalTracks = [];
    }

    let currentAudioIdx: number | null = null;
    if (typeof avplay.getCurrentStreamInfo === "function") {
      try {
        const current = avplay.getCurrentStreamInfo() ?? [];
        const activeAudio = current.find((t) => t.type === "AUDIO");
        if (activeAudio && Number.isInteger(activeAudio.index)) {
          currentAudioIdx = activeAudio.index;
        }
      } catch {
        // Optional stream info call.
      }
    }

    const audioList: Array<{ index: number; label: string; language?: string }> = [];
    const subList: Array<{ index: number; label: string; codec: string }> = [];

    for (const track of totalTracks) {
      const info = parseExtraInfo(track.extra_info);
      const language = info.language || info.track_lang || undefined;

      if (track.type === "AUDIO") {
        const channels = info.channels ? `${info.channels}ch` : "";
        const labelParts = [language, channels].filter(Boolean);
        audioList.push({
          index: track.index,
          label: labelParts.length > 0 ? labelParts.join(" · ") : `Audio ${audioList.length + 1}`,
          language,
        });
      } else if (track.type === "TEXT") {
        const codec = (info.subtitle_type || info.codec || "text").toLowerCase();
        subList.push({
          index: track.index,
          label: language || `Embedded subtitle ${subList.length + 1}`,
          codec,
        });
      }
    }

    this.nativeAudioTracks = audioList;
    this.nativeSubtitleTracks = subList;
    if (this.selectedAudioIndex === null) {
      this.selectedAudioIndex = currentAudioIdx ?? audioList[0]?.index ?? null;
    }
  }

  private emitTracks(): void {
    const audio: AudioTrackInfo[] = this.nativeAudioTracks.map((track) => ({
      id: `tizen-audio:${track.index}`,
      label: track.label,
      language: track.language,
      selected: this.selectedAudioIndex === track.index,
    }));

    const subtitles: SubtitleTrackInfo[] = [
      ...this.externalSubtitles.map((ext) => {
        const id = `ext:${ext.index}`;
        return {
          id,
          label: ext.label,
          codec: ext.codec,
          source: "external" as const,
          uri: ext.uri,
          selected: this.selectedSubtitleId === id,
        };
      }),
      ...this.nativeSubtitleTracks.map((sub) => {
        const id = `tizen-sub:${sub.index}`;
        return {
          id,
          label: sub.label,
          codec: sub.codec,
          source: "embedded" as const,
          selected: this.selectedSubtitleId === id,
        };
      }),
    ];

    this.callbacks.onTracksChange(audio, subtitles);
  }
}
