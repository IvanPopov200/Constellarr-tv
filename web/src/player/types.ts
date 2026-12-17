import type { ExternalSubtitle } from "../api/playback";

export type EngineKind = "html5-hls" | "tizen-avplay";

export interface AudioTrackInfo {
  id: string;
  label: string;
  language?: string;
  selected: boolean;
}

export interface SubtitleTrackInfo {
  id: string;
  label: string;
  codec: string;
  source: "off" | "external" | "embedded";
  uri?: string;
  selected: boolean;
}

export interface PlaybackQualityOption {
  label: string;
  shortLabel: string;
  maxBitrate: number | null;
}

export const CONVERTED_FALLBACK_BITRATE = 8_000_000;

export const PLAYBACK_QUALITY_OPTIONS: readonly PlaybackQualityOption[] = [
  { label: "Original file", shortLabel: "Original", maxBitrate: null },
  { label: "Converted · 20 Mbps", shortLabel: "20 Mbps", maxBitrate: 20_000_000 },
  { label: "Converted · 8 Mbps", shortLabel: "8 Mbps", maxBitrate: 8_000_000 },
  { label: "Converted · 3 Mbps", shortLabel: "3 Mbps", maxBitrate: 3_000_000 },
];

export function qualityButtonLabel(maxBitrate: number | null): string {
  const matched = PLAYBACK_QUALITY_OPTIONS.find((opt) => opt.maxBitrate === maxBitrate);
  if (matched) return matched.shortLabel;
  return maxBitrate === null ? "Original" : "Converted";
}

export interface LoadMediaOptions {
  startPositionSeconds: number;
  isHls: boolean;
  externalSubtitles: ExternalSubtitle[];
}

export interface EngineCallbacks {
  onReady(durationSeconds: number): void;
  onTimeUpdate(positionSeconds: number, durationSeconds: number): void;
  onPausedChange(paused: boolean): void;
  onBufferingChange(buffering: boolean): void;
  onTracksChange(audio: AudioTrackInfo[], subtitles: SubtitleTrackInfo[]): void;
  onEnded(): void;
  onError(redactedMessage: string): void;
}

export interface PlaybackEngine {
  readonly kind: EngineKind;
  load(sourceUrl: string, options: LoadMediaOptions): void;
  play(): void;
  pause(): void;
  togglePlayPause(): void;
  seekTo(seconds: number): void;
  seekBy(deltaSeconds: number): void;
  selectAudioTrack(id: string): void;
  selectSubtitleTrack(id: string | null): void;
  readonly supportsSubtitleDelay: boolean;
  getActiveSubtitleText(positionSeconds: number): string | null;
  renderSubtitleCanvas(canvas: HTMLCanvasElement, positionSeconds: number): void;
  destroy(): void;
}
