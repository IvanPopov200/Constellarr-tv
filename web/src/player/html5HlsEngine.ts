import Hls from "hls.js";
import type { FetchLike } from "../api/client";
import type { ExternalSubtitle } from "../api/playback";
import { redactStreamUrls } from "../api/types";
import { SubtitleController } from "./subtitles";
import type {
  AudioTrackInfo,
  EngineCallbacks,
  LoadMediaOptions,
  PlaybackEngine,
  SubtitleTrackInfo,
} from "./types";

/**
 * HTMLMediaElement.audioTracks is supported on LG webOS, Samsung Tizen, and Safari,
 * though omitted from standard TypeScript lib.dom.d.ts.
 */
interface NativeAudioTrack {
  id: string;
  label: string;
  language: string;
  enabled: boolean;
}

interface NativeAudioTrackList {
  readonly length: number;
  [index: number]: NativeAudioTrack | undefined;
  addEventListener?: (type: string, listener: EventListener) => void;
  removeEventListener?: (type: string, listener: EventListener) => void;
}

interface VideoElementWithAudioTracks extends HTMLVideoElement {
  readonly audioTracks?: NativeAudioTrackList;
}

function isFileProtocol(): boolean {
  return typeof window !== "undefined" && window.location?.protocol === "file:";
}

function safeDuration(raw: number): number {
  return Number.isFinite(raw) && raw > 0 ? raw : 0;
}

const MEDIA_ERR_ABORTED = 1;
const MEDIA_ERR_NETWORK = 2;
const MEDIA_ERR_DECODE = 3;
const MEDIA_ERR_SRC_NOT_SUPPORTED = 4;

function describeMediaError(video: HTMLVideoElement): string {
  const err = video.error;
  if (!err) return "Video playback failed.";
  const detail = err.message ? redactStreamUrls(err.message) : "";
  switch (err.code) {
    case MEDIA_ERR_ABORTED:
      return detail || "Playback was aborted.";
    case MEDIA_ERR_NETWORK:
      return detail || "A network error interrupted playback.";
    case MEDIA_ERR_DECODE:
      return detail || "This device could not decode the video stream.";
    case MEDIA_ERR_SRC_NOT_SUPPORTED:
      return detail || "This media format is not supported by this TV.";
    default:
      return detail || "Video playback failed.";
  }
}

export class Html5HlsEngine implements PlaybackEngine {
  readonly kind = "html5-hls" as const;

  private readonly video: VideoElementWithAudioTracks;
  private readonly callbacks: EngineCallbacks;
  private readonly subtitleController: SubtitleController;

  private hls: Hls | null = null;
  private destroyed = false;
  private externalSubtitles: ExternalSubtitle[] = [];
  private selectedSubtitleId: string | null = null;
  private pendingStartSeconds = 0;
  private startSeekApplied = false;
  private readyReported = false;
  private mediaRecoveryAttempts = 0;

  private readonly handleLoadedMetadata: () => void;
  private readonly handleDurationChange: () => void;
  private readonly handleTimeUpdate: () => void;
  private readonly handlePlay: () => void;
  private readonly handlePlaying: () => void;
  private readonly handlePause: () => void;
  private readonly handleWaiting: () => void;
  private readonly handleStalled: () => void;
  private readonly handleCanPlay: () => void;
  private readonly handleEnded: () => void;
  private readonly handleError: () => void;
  private readonly handleTracksChanged: () => void;

  constructor(
    videoElement: HTMLVideoElement,
    callbacks: EngineCallbacks,
    options: { fetchFn?: FetchLike } = {},
  ) {
    this.video = videoElement as VideoElementWithAudioTracks;
    this.callbacks = callbacks;
    this.subtitleController = new SubtitleController({ fetchFn: options.fetchFn });

    this.handleLoadedMetadata = () => {
      if (this.destroyed) return;
      this.applyPendingStartSeek();
      const dur = safeDuration(this.video.duration);
      if (!this.readyReported) {
        this.readyReported = true;
        this.callbacks.onReady(dur);
      }
      this.emitTracks();
    };

    this.handleDurationChange = () => {
      if (this.destroyed) return;
      const dur = safeDuration(this.video.duration);
      if (dur > 0) {
        if (!this.readyReported) {
          this.readyReported = true;
          this.callbacks.onReady(dur);
        } else {
          this.callbacks.onTimeUpdate(this.safeCurrentTime(), dur);
        }
      }
    };

    this.handleTimeUpdate = () => {
      if (this.destroyed) return;
      this.callbacks.onTimeUpdate(this.safeCurrentTime(), safeDuration(this.video.duration));
    };

    this.handlePlay = () => {
      if (this.destroyed) return;
      this.callbacks.onPausedChange(false);
    };

    this.handlePlaying = () => {
      if (this.destroyed) return;
      this.callbacks.onBufferingChange(false);
      this.callbacks.onPausedChange(false);
    };

    this.handlePause = () => {
      if (this.destroyed) return;
      if (!this.video.ended) {
        this.callbacks.onPausedChange(true);
      }
    };

    this.handleWaiting = () => {
      if (this.destroyed) return;
      this.callbacks.onBufferingChange(true);
    };

    this.handleStalled = () => {
      if (this.destroyed) return;
      this.callbacks.onBufferingChange(true);
    };

    this.handleCanPlay = () => {
      if (this.destroyed) return;
      this.callbacks.onBufferingChange(false);
    };

    this.handleEnded = () => {
      if (this.destroyed) return;
      this.callbacks.onEnded();
    };

    this.handleError = () => {
      if (this.destroyed) return;
      this.callbacks.onError(redactStreamUrls(describeMediaError(this.video)));
    };

    this.handleTracksChanged = () => {
      if (this.destroyed) return;
      this.emitTracks();
    };

    this.attachVideoListeners();
  }

  load(sourceUrl: string, options: LoadMediaOptions): void {
    if (this.destroyed) return;

    this.teardownHls();
    this.subtitleController.clear();
    this.externalSubtitles = [...options.externalSubtitles];
    this.selectedSubtitleId = null;
    this.pendingStartSeconds =
      Number.isFinite(options.startPositionSeconds) && options.startPositionSeconds > 0
        ? options.startPositionSeconds
        : 0;
    this.startSeekApplied = false;
    this.readyReported = false;
    this.mediaRecoveryAttempts = 0;

    this.disableAllNativeTextTracks();
    this.callbacks.onBufferingChange(true);

    const isHlsSource = options.isHls || /\.m3u8(\?|$)/i.test(sourceUrl);
    if (isHlsSource && Hls.isSupported()) {
      const hls = new Hls({
        // Packaged webOS/Tizen apps run from file:// where Web Worker blob/CORS loading fails on Chromium 68+.
        enableWorker: !isFileProtocol(),
        lowLatencyMode: false,
        startPosition: this.pendingStartSeconds > 0 ? this.pendingStartSeconds : -1,
        backBufferLength: 30,
        maxBufferLength: 30,
        renderTextTracksNatively: false,
      });
      this.hls = hls;

      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        if (this.destroyed || this.hls !== hls) return;
        this.applyPendingStartSeek();
        this.emitTracks();
        this.startPlayback();
      });

      hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => {
        if (this.destroyed || this.hls !== hls) return;
        this.emitTracks();
      });

      hls.on(Hls.Events.AUDIO_TRACK_SWITCHED, () => {
        if (this.destroyed || this.hls !== hls) return;
        this.emitTracks();
      });

      hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => {
        if (this.destroyed || this.hls !== hls) return;
        this.emitTracks();
      });

      hls.on(Hls.Events.SUBTITLE_TRACK_SWITCH, () => {
        if (this.destroyed || this.hls !== hls) return;
        this.emitTracks();
      });

      hls.on(Hls.Events.ERROR, (_event, data) => {
        if (this.destroyed || this.hls !== hls) return;
        if (!data.fatal) return;

        if (data.type === Hls.ErrorTypes.MEDIA_ERROR && this.mediaRecoveryAttempts < 1) {
          this.mediaRecoveryAttempts += 1;
          hls.recoverMediaError();
          return;
        }

        const rawDetail = data.details ? `HLS playback error (${data.details}).` : "HLS playback error.";
        this.callbacks.onError(redactStreamUrls(rawDetail));
      });

      hls.loadSource(sourceUrl);
      hls.attachMedia(this.video);
    } else {
      this.video.src = sourceUrl;
      this.video.load();
      this.emitTracks();
      this.startPlayback();
    }
  }

  play(): void {
    if (this.destroyed) return;
    this.startPlayback();
  }

  pause(): void {
    if (this.destroyed) return;
    try {
      this.video.pause();
    } catch {
      // Ignore pause errors on uninitialized elements.
    }
  }

  togglePlayPause(): void {
    if (this.destroyed) return;
    if (this.video.paused) {
      this.play();
    } else {
      this.pause();
    }
  }

  seekTo(seconds: number): void {
    if (this.destroyed || !Number.isFinite(seconds)) return;
    const duration = safeDuration(this.video.duration);
    const clamped =
      duration > 1 ? Math.max(0, Math.min(seconds, duration - 1)) : Math.max(0, seconds);
    try {
      this.video.currentTime = clamped;
      this.callbacks.onTimeUpdate(clamped, duration);
    } catch {
      // If metadata is not ready yet, remember target for loadedmetadata.
      this.pendingStartSeconds = clamped;
      this.startSeekApplied = false;
    }
  }

  seekBy(deltaSeconds: number): void {
    if (this.destroyed || !Number.isFinite(deltaSeconds)) return;
    this.seekTo(this.safeCurrentTime() + deltaSeconds);
  }

  selectAudioTrack(id: string): void {
    if (this.destroyed) return;

    if (id.startsWith("hls:") && this.hls) {
      const hlsId = Number(id.slice(4));
      if (Number.isInteger(hlsId) && hlsId >= 0) {
        this.hls.audioTrack = hlsId;
        this.emitTracks();
      }
      return;
    }

    if (id.startsWith("native:") && this.video.audioTracks) {
      const targetKey = id.slice(7);
      const list = this.video.audioTracks;
      for (let i = 0; i < list.length; i++) {
        const track = list[i];
        if (!track) continue;
        const trackKey = track.id || String(i);
        track.enabled = trackKey === targetKey;
      }
      this.emitTracks();
    }
  }

  selectSubtitleTrack(id: string | null): void {
    if (this.destroyed) return;

    if (!id || id === "off") {
      this.selectedSubtitleId = null;
      this.subtitleController.clear();
      if (this.hls) {
        this.hls.subtitleTrack = -1;
      }
      this.disableAllNativeTextTracks();
      this.emitTracks();
      return;
    }

    if (id.startsWith("ext:")) {
      const targetIndex = Number(id.slice(4));
      const matched = this.externalSubtitles.find((s) => s.index === targetIndex);
      if (!matched) return;
      this.selectedSubtitleId = id;
      if (this.hls) {
        this.hls.subtitleTrack = -1;
      }
      this.disableAllNativeTextTracks();
      this.emitTracks();
      void this.subtitleController
        .loadExternal(matched)
        .then(() => {
          if (!this.destroyed && this.readyReported && this.selectedSubtitleId === id) {
            this.callbacks.onTimeUpdate(this.safeCurrentTime(), safeDuration(this.video.duration));
          }
        })
        .catch(() => {
          // Subtitle fetch failures should never crash active video playback.
        });
      return;
    }

    if (id.startsWith("hls-sub:") && this.hls) {
      const subId = Number(id.slice(8));
      if (!Number.isInteger(subId) || subId < 0) return;
      this.subtitleController.clear();
      this.selectedSubtitleId = id;
      this.hls.subtitleDisplay = false;
      this.hls.subtitleTrack = subId;
      this.syncNativeTextTrackMode(subId);
      this.emitTracks();
      return;
    }

    if (id.startsWith("emb:")) {
      const targetIdx = Number(id.slice(4));
      this.subtitleController.clear();
      this.selectedSubtitleId = id;
      this.syncNativeTextTrackMode(targetIdx);
      this.emitTracks();
    }
  }

  get supportsSubtitleDelay(): boolean {
    return this.selectedSubtitleId?.startsWith("ext:") === true;
  }

  getActiveSubtitleText(positionSeconds: number): string | null {
    if (this.destroyed || !this.selectedSubtitleId) return null;

    if (this.selectedSubtitleId.startsWith("ext:")) {
      return this.subtitleController.getActiveText(positionSeconds);
    }

    // Embedded WebVTT / HLS text track cues rendered cleanly via our 10-foot overlay.
    const textTracks = this.video.textTracks;
    if (!textTracks) return null;
    const lines: string[] = [];
    for (let i = 0; i < textTracks.length; i++) {
      const track = textTracks[i];
      if (!track || track.mode === "disabled") continue;
      const activeCues = track.activeCues;
      if (!activeCues) continue;
      for (let c = 0; c < activeCues.length; c++) {
        const cue = activeCues[c] as { text?: string } | undefined;
        const text = cue?.text?.trim();
        if (text) {
          lines.push(text.replace(/<[^>]+>/g, ""));
        }
      }
    }
    return lines.length > 0 ? lines.join("\n") : null;
  }

  renderSubtitleCanvas(canvas: HTMLCanvasElement, positionSeconds: number): void {
    if (this.destroyed) return;
    this.subtitleController.renderCanvas(canvas, positionSeconds);
  }

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    this.detachVideoListeners();
    this.teardownHls();
    this.subtitleController.destroy();
    try {
      this.video.pause();
      this.video.removeAttribute("src");
      this.video.load();
    } catch {
      // Ignore cleanup errors during teardown.
    }
  }

  private safeCurrentTime(): number {
    const t = this.video.currentTime;
    return Number.isFinite(t) && t >= 0 ? t : 0;
  }

  private startPlayback(): void {
    try {
      const result = this.video.play();
      if (result && typeof result.catch === "function") {
        result.catch((err: unknown) => {
          if (this.destroyed) return;
          // Autoplay policy blocks may keep video paused without being a fatal stream error.
          const name = err instanceof Error ? err.name : "";
          if (name === "NotAllowedError" || name === "AbortError") {
            this.callbacks.onPausedChange(true);
            return;
          }
          const msg = err instanceof Error ? err.message : "Could not start playback.";
          this.callbacks.onError(redactStreamUrls(msg));
        });
      }
    } catch {
      this.callbacks.onPausedChange(true);
    }
  }

  private applyPendingStartSeek(): void {
    if (this.startSeekApplied || this.pendingStartSeconds <= 0) return;
    this.startSeekApplied = true;
    const duration = safeDuration(this.video.duration);
    const target =
      duration > 1
        ? Math.max(0, Math.min(this.pendingStartSeconds, duration - 1))
        : this.pendingStartSeconds;
    try {
      if (Math.abs(this.video.currentTime - target) > 0.5) {
        this.video.currentTime = target;
      }
    } catch {
      // Allow hls.js startPosition or subsequent seek to handle it.
    }
  }

  private teardownHls(): void {
    if (this.hls) {
      try {
        this.hls.destroy();
      } catch {
        // Ignore hls.js destroy errors.
      }
      this.hls = null;
    }
  }

  private disableAllNativeTextTracks(): void {
    const textTracks = this.video.textTracks;
    if (!textTracks) return;
    for (let i = 0; i < textTracks.length; i++) {
      const track = textTracks[i];
      if (track) {
        track.mode = "disabled";
      }
    }
  }

  private syncNativeTextTrackMode(activeIndex: number): void {
    const textTracks = this.video.textTracks;
    if (!textTracks) return;
    for (let i = 0; i < textTracks.length; i++) {
      const track = textTracks[i];
      if (!track) continue;
      // "hidden" populates activeCues without displaying undersized browser-native captions.
      track.mode = i === activeIndex ? "hidden" : "disabled";
    }
  }

  private collectAudioTracks(): AudioTrackInfo[] {
    if (this.hls && this.hls.audioTracks.length > 0) {
      return this.hls.audioTracks.map((track, idx) => ({
        id: `hls:${track.id}`,
        label: track.name || track.lang || `Audio ${idx + 1}`,
        language: track.lang || undefined,
        selected: this.hls?.audioTrack === track.id,
      }));
    }

    const native = this.video.audioTracks;
    if (native && native.length > 0) {
      const result: AudioTrackInfo[] = [];
      for (let i = 0; i < native.length; i++) {
        const track = native[i];
        if (!track) continue;
        result.push({
          id: `native:${track.id || i}`,
          label: track.label || track.language || `Audio ${i + 1}`,
          language: track.language || undefined,
          selected: Boolean(track.enabled),
        });
      }
      return result;
    }

    return [];
  }

  private collectSubtitleTracks(): SubtitleTrackInfo[] {
    const tracks: SubtitleTrackInfo[] = [];

    for (const ext of this.externalSubtitles) {
      const id = `ext:${ext.index}`;
      tracks.push({
        id,
        label: ext.label,
        codec: ext.codec,
        source: "external",
        uri: ext.uri,
        selected: this.selectedSubtitleId === id,
      });
    }

    if (this.hls && this.hls.subtitleTracks.length > 0) {
      for (let i = 0; i < this.hls.subtitleTracks.length; i++) {
        const sub = this.hls.subtitleTracks[i];
        if (!sub) continue;
        const id = `hls-sub:${sub.id}`;
        tracks.push({
          id,
          label: sub.name || sub.lang || `Subtitle ${i + 1}`,
          codec: "vtt",
          source: "embedded",
          selected: this.selectedSubtitleId === id,
        });
      }
    } else if (this.video.textTracks && this.video.textTracks.length > 0) {
      const list = this.video.textTracks;
      for (let i = 0; i < list.length; i++) {
        const track = list[i];
        if (!track) continue;
        if (track.kind !== "subtitles" && track.kind !== "captions") continue;
        const id = `emb:${i}`;
        tracks.push({
          id,
          label: track.label || track.language || `Subtitle ${i + 1}`,
          codec: "vtt",
          source: "embedded",
          selected: this.selectedSubtitleId === id,
        });
      }
    }

    return tracks;
  }

  private emitTracks(): void {
    this.callbacks.onTracksChange(this.collectAudioTracks(), this.collectSubtitleTracks());
  }

  private attachVideoListeners(): void {
    this.video.addEventListener("loadedmetadata", this.handleLoadedMetadata);
    this.video.addEventListener("durationchange", this.handleDurationChange);
    this.video.addEventListener("timeupdate", this.handleTimeUpdate);
    this.video.addEventListener("play", this.handlePlay);
    this.video.addEventListener("playing", this.handlePlaying);
    this.video.addEventListener("pause", this.handlePause);
    this.video.addEventListener("waiting", this.handleWaiting);
    this.video.addEventListener("stalled", this.handleStalled);
    this.video.addEventListener("canplay", this.handleCanPlay);
    this.video.addEventListener("ended", this.handleEnded);
    this.video.addEventListener("error", this.handleError);

    this.video.audioTracks?.addEventListener?.("addtrack", this.handleTracksChanged);
    this.video.audioTracks?.addEventListener?.("removetrack", this.handleTracksChanged);
    this.video.audioTracks?.addEventListener?.("change", this.handleTracksChanged);

    this.video.textTracks?.addEventListener?.("addtrack", this.handleTracksChanged);
    this.video.textTracks?.addEventListener?.("removetrack", this.handleTracksChanged);
    this.video.textTracks?.addEventListener?.("change", this.handleTracksChanged);
  }

  private detachVideoListeners(): void {
    this.video.removeEventListener("loadedmetadata", this.handleLoadedMetadata);
    this.video.removeEventListener("durationchange", this.handleDurationChange);
    this.video.removeEventListener("timeupdate", this.handleTimeUpdate);
    this.video.removeEventListener("play", this.handlePlay);
    this.video.removeEventListener("playing", this.handlePlaying);
    this.video.removeEventListener("pause", this.handlePause);
    this.video.removeEventListener("waiting", this.handleWaiting);
    this.video.removeEventListener("stalled", this.handleStalled);
    this.video.removeEventListener("canplay", this.handleCanPlay);
    this.video.removeEventListener("ended", this.handleEnded);
    this.video.removeEventListener("error", this.handleError);

    this.video.audioTracks?.removeEventListener?.("addtrack", this.handleTracksChanged);
    this.video.audioTracks?.removeEventListener?.("removetrack", this.handleTracksChanged);
    this.video.audioTracks?.removeEventListener?.("change", this.handleTracksChanged);

    this.video.textTracks?.removeEventListener?.("addtrack", this.handleTracksChanged);
    this.video.textTracks?.removeEventListener?.("removetrack", this.handleTracksChanged);
    this.video.textTracks?.removeEventListener?.("change", this.handleTracksChanged);
  }
}
