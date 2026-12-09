// Ported 1:1 from app/src/main/java/app/constellarr/tv/player/PlaybackReporter.kt.

import type { PlaybackEvent, PlaybackReportState } from "../api/playback";

export const DEFAULT_REPORT_INTERVAL_MS = 10_000;
export const DEFAULT_REPORT_GAP_MS = 1_000;
export const DEFAULT_REPORT_TIMEOUT_MS = 10_000;
export const DEFAULT_END_SLACK_SECONDS = 30.0;

export type ReportEvent = PlaybackEvent;
export type ReportState = Required<PlaybackReportState>;

export interface PlaybackReporterOptions {
  send: (event: ReportEvent, state: ReportState, signal: AbortSignal) => Promise<void>;
  initialPositionSeconds: number;
  nowMs?: () => number;
  reportIntervalMs?: number;
  reportGapMs?: number;
  reportTimeoutMs?: number;
  endSlackSeconds?: number;
}

type Phase = "Idle" | "Playing" | "Failed" | "Stopped";
type PendingSeek = "Load" | "User";

interface QueuedReport {
  event: ReportEvent;
  state: ReportState;
}

export class PlaybackReporter {
  private readonly send: (event: ReportEvent, state: ReportState, signal: AbortSignal) => Promise<void>;
  private readonly nowMs: () => number;
  private readonly reportIntervalMs: number;
  private readonly reportGapMs: number;
  private readonly reportTimeoutMs: number;
  private readonly endSlackSeconds: number;

  private readonly queue: QueuedReport[] = [];
  private draining = false;
  private closed = false;
  private drainPromise: Promise<void> = Promise.resolve();

  private phase: Phase = "Idle";
  private paused = false;
  private lastReportMs = 0;
  private trailingTimer: ReturnType<typeof globalThis.setTimeout> | null = null;

  // Always reflects the engine's latest clock sample (never a seek target); before the first sample, the resume point.
  private clockSeconds: number;
  private pendingSeek: PendingSeek | null = "Load";

  constructor(options: PlaybackReporterOptions) {
    this.send = options.send;
    this.nowMs = options.nowMs ?? (() => Date.now());
    this.reportIntervalMs = options.reportIntervalMs ?? DEFAULT_REPORT_INTERVAL_MS;
    this.reportGapMs = options.reportGapMs ?? DEFAULT_REPORT_GAP_MS;
    this.reportTimeoutMs = options.reportTimeoutMs ?? DEFAULT_REPORT_TIMEOUT_MS;
    this.endSlackSeconds = options.endSlackSeconds ?? DEFAULT_END_SLACK_SECONDS;
    this.clockSeconds =
      Number.isFinite(options.initialPositionSeconds) && options.initialPositionSeconds > 0
        ? options.initialPositionSeconds
        : 0;
  }

  start(): void {
    if (this.phase !== "Idle") return;
    this.phase = "Playing";
    this.lastReportMs = this.nowMs();
    this.enqueue("Start", this.snapshot());
  }

  // Engine clock samples drive periodic reports; the first sample after a user seek flushes promptly.
  onTick(seconds: number): void {
    if (this.phase === "Failed" || this.phase === "Stopped") return;
    if (!Number.isFinite(seconds) || seconds < 0) return;
    const seekLanded = this.pendingSeek === "User";
    this.clockSeconds = seconds;
    this.pendingSeek = null;
    if (seekLanded) {
      this.scheduleSoon();
    } else if (
      this.phase === "Playing" &&
      !this.paused &&
      this.trailingTimer === null &&
      this.nowMs() - this.lastReportMs >= this.reportIntervalMs
    ) {
      this.flushProgress();
    }
  }

  onPausedChanged(isPaused: boolean): void {
    if (isPaused === this.paused) return;
    this.paused = isPaused;
    this.scheduleSoon();
  }

  onSeeked(): void {
    this.pendingSeek = "User";
  }

  positionSeconds(): number {
    return this.clockSeconds;
  }

  // A stop without an error is only end-of-film when runtime is known, no seek followed the last sample,
  // and that sample is within 30s of the runtime; otherwise it indicates a dropped stream.
  onEnded(durationSeconds: number): boolean {
    if (
      this.pendingSeek !== null ||
      !Number.isFinite(durationSeconds) ||
      durationSeconds <= 0 ||
      this.clockSeconds < durationSeconds - this.endSlackSeconds
    ) {
      return false;
    }
    this.clockSeconds = durationSeconds;
    return true;
  }

  // Jellyfin ignores position on a failed stop, so send the last sample as progress before failing.
  onFailed(): void {
    if (this.phase !== "Playing") return;
    this.flushProgress();
    this.phase = "Failed";
  }

  onBackground(): void {
    if (this.phase === "Playing") {
      this.flushProgress();
    }
  }

  stop(): void {
    this.cancelTrailing();
    if (this.phase === "Playing" || this.phase === "Failed") {
      this.enqueue("Stopped", this.snapshot(this.phase === "Failed"));
    }
    this.phase = "Stopped";
    this.closed = true;
  }

  /** Resolves when all currently enqueued reports have finished sending or timed out. */
  whenIdle(): Promise<void> {
    return this.drainPromise;
  }

  private snapshot(failed = false): ReportState {
    return {
      positionSeconds: this.clockSeconds,
      paused: this.paused,
      failed,
    };
  }

  private enqueue(event: ReportEvent, state: ReportState): void {
    if (this.closed) return;
    this.queue.push({ event, state });
    if (!this.draining) {
      this.draining = true;
      this.drainPromise = this.drainQueue();
    }
  }

  private async drainQueue(): Promise<void> {
    try {
      while (this.queue.length > 0) {
        const item = this.queue.shift();
        if (!item) continue;

        const controller = new AbortController();
        let timer: ReturnType<typeof globalThis.setTimeout> | null = null;
        try {
          const timeoutPromise = new Promise<void>((resolve) => {
            timer = globalThis.setTimeout(() => {
              controller.abort();
              resolve();
            }, this.reportTimeoutMs);
          });

          // Abandon hung reports so one stalled call never blocks stop or a subsequent start.
          const sendPromise = Promise.resolve()
            .then(() => this.send(item.event, item.state, controller.signal))
            .catch(() => {
              // Swallow transient network errors so the serialized queue keeps draining.
            });

          await Promise.race([sendPromise, timeoutPromise]);
        } finally {
          if (timer !== null) {
            globalThis.clearTimeout(timer);
          }
        }
      }
    } finally {
      this.draining = false;
      if (this.queue.length > 0) {
        this.draining = true;
        this.drainPromise = this.drainQueue();
      }
    }
  }

  private cancelTrailing(): void {
    if (this.trailingTimer !== null) {
      globalThis.clearTimeout(this.trailingTimer);
      this.trailingTimer = null;
    }
  }

  private flushProgress(): void {
    this.cancelTrailing();
    this.lastReportMs = this.nowMs();
    this.enqueue("Progress", this.snapshot());
  }

  private scheduleSoon(): void {
    if (this.phase !== "Playing" || this.trailingTimer !== null) return;
    const waitMs = this.lastReportMs + this.reportGapMs - this.nowMs();
    if (waitMs <= 0) {
      this.flushProgress();
    } else {
      this.trailingTimer = globalThis.setTimeout(() => {
        this.trailingTimer = null;
        if (this.phase === "Playing") {
          this.flushProgress();
        }
      }, waitMs);
    }
  }
}
