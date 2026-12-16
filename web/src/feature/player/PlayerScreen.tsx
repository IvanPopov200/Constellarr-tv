import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type FormEvent,
  type JSX,
  type MouseEvent,
  type RefObject,
} from "react";
import { formatClock, formatEpisodeCode, type StatusModel } from "../../api/formatters";
import {
  detectSmartTvCapabilities,
  isConversionRequired,
  isPasswordRequired,
  PlaybackApi,
  type PlaybackPlan,
  type PlaybackTarget,
  type PlayMethod,
} from "../../api/playback";
import { TvApi, type Episode, type Series } from "../../api/tv";
import { ApiError, isAbortError, redactStreamUrls } from "../../api/types";
import { sendsInTheClear } from "../../api/urlSafety";
import type { PlatformAdapter } from "../../platform/types";
import {
  CONVERTED_FALLBACK_BITRATE,
  createPlaybackEngine,
  PLAYBACK_QUALITY_OPTIONS,
  PlaybackReporter,
  qualityButtonLabel,
  shouldUseTizenAvplay,
  type AudioTrackInfo,
  type PlaybackEngine,
  type SubtitleTrackInfo,
} from "../../player";
import type { SessionState } from "../../session";
import {
  useBackHandler,
  useMediaKeyHandler,
  usePointerFocusHandlers,
  useTvFocus,
} from "../../ui/focus";
import type { TvPreferences } from "../../ui/preferences";
import {
  TvButton,
  TvConfirmDialog,
  TvProgressBar,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

const RESUME_MIN_SECONDS = 10;
const RESUME_MAX_FRACTION = 0.9;
const UP_NEXT_WINDOW_SECONDS = 45;
const SEEK_STEP_SECONDS = 10;
const OVERLAY_AUTO_HIDE_MS = 4_000;

type DrawerPanel = "audio" | "subtitles" | "quality";

interface UpNextEpisode {
  seriesId: string;
  episodeId: string;
  season: number;
  number: number;
  title: string;
}

interface CleartextPrompt {
  title: string;
  message: string;
  resolve: (allowed: boolean) => void;
}

export interface PlayerScreenProps {
  target: PlaybackTarget;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  platform: PlatformAdapter;
  preferences: TvPreferences;
  onPlayNextEpisode: (seriesId: string, nextEpisodeId: string) => void;
  onClose: () => void;
}

function selectResumePoint(resumeSeconds: number, durationSeconds: number): number {
  if (!Number.isFinite(resumeSeconds) || resumeSeconds <= RESUME_MIN_SECONDS) return 0;
  if (
    Number.isFinite(durationSeconds) &&
    durationSeconds > 0 &&
    resumeSeconds >= durationSeconds * RESUME_MAX_FRACTION
  ) {
    return 0;
  }
  return resumeSeconds;
}

function episodeHasPlayableFile(episode: Episode): boolean {
  return episode.files.some((file) => !file.missing);
}

function findNextPlayableEpisode(series: Series, currentEpisodeId: string): UpNextEpisode | null {
  const current = series.episodes.find((ep) => ep.id === currentEpisodeId);
  if (!current) return null;

  const filtered =
    current.season > 0
      ? series.episodes.filter((ep) => ep.season > 0)
      : series.episodes.filter((ep) => ep.season === current.season);

  const ordered = [...filtered].sort((a, b) => {
    if (a.season !== b.season) return a.season - b.season;
    if (a.number !== b.number) return a.number - b.number;
    return a.id.localeCompare(b.id);
  });

  const currentIndex = ordered.findIndex((ep) => ep.id === currentEpisodeId);
  if (currentIndex < 0) return null;

  const next = ordered.slice(currentIndex + 1).find(episodeHasPlayableFile);
  if (!next) return null;

  return {
    seriesId: series.id.trim().length > 0 ? series.id : next.seriesId,
    episodeId: next.id,
    season: next.season,
    number: next.number,
    title: next.title,
  };
}

function shouldShowUpNext(positionSeconds: number, durationSeconds: number): boolean {
  if (!Number.isFinite(durationSeconds) || durationSeconds <= 0) return false;
  if (!Number.isFinite(positionSeconds) || positionSeconds <= 0) return false;
  return durationSeconds - positionSeconds <= UP_NEXT_WINDOW_SECONDS;
}

function formatUpNextLabel(upNext: UpNextEpisode): string {
  const code = formatEpisodeCode(upNext.season, upNext.number);
  const parts = [code, upNext.title.trim()].filter((part) => part.length > 0);
  return parts.length > 0 ? `Up next: ${parts.join(" · ")}` : "Up next";
}

function clampSeekTarget(targetSeconds: number, durationSeconds: number): number {
  if (!Number.isFinite(targetSeconds)) return 0;
  if (Number.isFinite(durationSeconds) && durationSeconds > 1) {
    return Math.max(0, Math.min(targetSeconds, durationSeconds - 1));
  }
  return Math.max(0, targetSeconds);
}

function playMethodStatus(method: PlayMethod): StatusModel {
  switch (method) {
    case "DirectPlay":
      return { label: "Direct Play", tone: "success" };
    case "DirectStream":
      return { label: "Direct Stream", tone: "info" };
    case "Transcode":
      return { label: "Transcode", tone: "signal" };
  }
}

function targetStorageKey(target: PlaybackTarget): string {
  return target.kind === "movie"
    ? `movie:${target.id}`
    : `episode:${target.seriesId}:${target.episodeId}`;
}

export function PlayerScreen(props: {
  target: PlaybackTarget;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  platform: PlatformAdapter;
  preferences: TvPreferences;
  onPlayNextEpisode: (seriesId: string, nextEpisodeId: string) => void;
  onClose: () => void;
}): JSX.Element {
  return <PlayerSession key={targetStorageKey(props.target)} {...props} />;
}

function PlayerSession({
  target,
  signedIn,
  platform,
  preferences,
  onPlayNextEpisode,
  onClose,
}: PlayerScreenProps): JSX.Element {
  const [qualityBitrate, setQualityBitrate] = useState<number | null>(null);
  const [allowVideoTranscodeOverride, setAllowVideoTranscodeOverride] = useState(false);
  const [startPosition, setStartPosition] = useState<number | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const [loading, setLoading] = useState(true);
  const [plan, setPlan] = useState<PlaybackPlan | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [cleartextPrompt, setCleartextPrompt] = useState<CleartextPrompt | null>(null);

  const cleartextPromptRef = useRef<CleartextPrompt | null>(null);
  cleartextPromptRef.current = cleartextPrompt;

  useEffect(() => {
    return () => {
      cleartextPromptRef.current?.resolve(false);
    };
  }, []);

  const confirmCleartextIfNeeded = useCallback(
    (url: string, title: string, subject: string): Promise<boolean> => {
      if (!sendsInTheClear(url)) return Promise.resolve(true);
      return new Promise<boolean>((resolve) => {
        const prompt: CleartextPrompt = {
          title,
          message: `This address (${url}) uses unencrypted http:// across the internet. Your ${subject} would be sent in the clear. Continue anyway?`,
          resolve: (allowed: boolean) => {
            setCleartextPrompt((current) => (current === prompt ? null : current));
            resolve(allowed);
          },
        };
        setCleartextPrompt(prompt);
      });
    },
    [],
  );

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    setPlan(null);

    const capabilities = detectSmartTvCapabilities(platform.platform, {
      allowDirectStreamRemux: preferences.allowDirectStreamRemux,
      allowClientPgsSubtitles: preferences.allowClientPgsSubtitles,
    });

    void (async () => {
      try {
        const loaded = await PlaybackApi.loadPlayback({
          client: signedIn.api,
          target,
          mayReach: (jellyfinUrl) =>
            confirmCleartextIfNeeded(
              jellyfinUrl,
              "Jellyfin is not encrypted",
              "Jellyfin sign-in and stream",
            ),
          capabilities,
          maxBitrate: qualityBitrate,
          allowVideoTranscode: preferences.autoVideoTranscode || allowVideoTranscodeOverride,
          deviceName: platform.defaultDeviceName(),
          signal: controller.signal,
        });
        if (!controller.signal.aborted) {
          setPlan(loaded);
          setLoading(false);
        }
      } catch (err) {
        if (controller.signal.aborted || isAbortError(err)) return;
        setLoadError(err);
        setLoading(false);
      }
    })();

    return () => {
      controller.abort();
    };
  }, [
    allowVideoTranscodeOverride,
    confirmCleartextIfNeeded,
    platform,
    preferences.allowClientPgsSubtitles,
    preferences.allowDirectStreamRemux,
    preferences.autoVideoTranscode,
    qualityBitrate,
    reloadNonce,
    signedIn.api,
    signedIn.connection,
    target,
  ]);

  const resumeSeconds = plan ? selectResumePoint(plan.resumeSeconds, plan.durationSeconds) : 0;
  const needsPassword = loadError !== null && isPasswordRequired(loadError);
  const needsConversion = loadError !== null && isConversionRequired(loadError);
  const showResumePrompt = !loading && !loadError && plan !== null && startPosition === null && resumeSeconds > 0;
  const showGenericError = !loading && loadError !== null && !needsPassword && !needsConversion;
  const showActivePlayer = !loading && !loadError && plan !== null && !showResumePrompt;

  // Handle Back key on non-active setup screens when no modal dialog is capturing Back.
  useBackHandler(
    () => {
      onClose();
      return true;
    },
    (loading || showGenericError || showResumePrompt) && cleartextPrompt === null,
  );

  const safeErrorMessage =
    loadError instanceof ApiError
      ? redactStreamUrls(loadError.message)
      : "Something went wrong while getting the stream ready.";

  return (
    <div className="tv-player" data-focus-trap="true">
      {loading ? (
        <div
          style={{
            width: "100%",
            height: "100%",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: "var(--overscan-y) var(--overscan-x)",
          }}
        >
          <TvStatePanel
            title="Getting the stream ready"
            message={qualityBitrate === null ? "Connecting to Jellyfin…" : "Preparing converted stream…"}
            tone="loading"
            actionLabel="Close"
            onAction={onClose}
          />
        </div>
      ) : null}

      {!loading && needsPassword ? (
        <JellyfinPasswordDialog
          note={safeErrorMessage}
          onSubmit={async (password) => {
            const allowed = await confirmCleartextIfNeeded(
              signedIn.connection.serverUrl,
              "Server is not encrypted",
              "Jellyfin password",
            );
            if (!allowed) return false;
            await PlaybackApi.connectPlayback(signedIn.api, password);
            return true;
          }}
          onConnected={() => setReloadNonce((n) => n + 1)}
          onClose={onClose}
        />
      ) : null}

      {!loading && needsConversion ? (
        <TvConfirmDialog
          open
          title="Server video conversion required"
          message={`${safeErrorMessage} Converting video on the server uses server CPU and may reduce picture quality. Continue?`}
          confirmLabel="Convert and play"
          cancelLabel="Cancel"
          onConfirm={() => setAllowVideoTranscodeOverride(true)}
          onCancel={onClose}
        />
      ) : null}

      {showGenericError ? (
        <PlayerNoticeView
          title="This title cannot play right now"
          message={safeErrorMessage}
          tone="error"
          primaryLabel="Try again"
          onPrimary={() => setReloadNonce((n) => n + 1)}
          onClose={onClose}
        />
      ) : null}

      {showResumePrompt && plan ? (
        <PlayerNoticeView
          title={plan.title.trim() || "Resume playback"}
          subtitle={plan.subtitle}
          message={`You stopped at ${formatClock(resumeSeconds)}.`}
          tone="neutral"
          primaryLabel={`Resume from ${formatClock(resumeSeconds)}`}
          onPrimary={() => setStartPosition(resumeSeconds)}
          secondaryLabel="Start over"
          onSecondary={() => setStartPosition(0)}
          onClose={onClose}
        />
      ) : null}

      {showActivePlayer && plan ? (
        <ActivePlaybackView
          key={plan.playSessionId}
          target={target}
          plan={plan}
          signedIn={signedIn}
          platform={platform}
          startPosition={startPosition ?? 0}
          qualityBitrate={qualityBitrate}
          onQualityChange={(nextQuality, pos) => {
            setStartPosition(pos);
            setQualityBitrate(nextQuality);
          }}
          onRetry={(pos) => {
            setStartPosition(pos);
            setReloadNonce((n) => n + 1);
          }}
          onPlayNextEpisode={onPlayNextEpisode}
          onClose={onClose}
        />
      ) : null}

      {cleartextPrompt ? (
        <TvConfirmDialog
          open
          title={cleartextPrompt.title}
          message={cleartextPrompt.message}
          confirmLabel="Continue anyway"
          cancelLabel="Cancel"
          destructive
          onConfirm={() => cleartextPrompt.resolve(true)}
          onCancel={() => cleartextPrompt.resolve(false)}
        />
      ) : null}
    </div>
  );
}

function PlayerNoticeView({
  title,
  subtitle,
  message,
  tone,
  primaryLabel,
  onPrimary,
  secondaryLabel,
  onSecondary,
  onClose,
}: {
  title: string;
  subtitle?: string | null;
  message: string;
  tone: "neutral" | "error";
  primaryLabel?: string;
  onPrimary?: () => void;
  secondaryLabel?: string;
  onSecondary?: () => void;
  onClose: () => void;
}): JSX.Element {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const { focusFirstInScope } = useTvFocus();

  useEffect(() => {
    const id = window.requestAnimationFrame(() => {
      focusFirstInScope(containerRef.current);
    });
    return () => window.cancelAnimationFrame(id);
  }, [focusFirstInScope, title, primaryLabel]);

  return (
    <div
      ref={containerRef}
      style={{
        width: "100%",
        height: "100%",
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
        padding: "var(--overscan-y) var(--overscan-x)",
        background: "var(--color-background)",
      }}
    >
      <div className={`tv-state-panel tv-state-panel--${tone}`} style={{ margin: 0 }}>
        <h2 className="tv-state-panel__title">{title}</h2>
        {subtitle ? (
          <p className="tv-page-subtitle" style={{ marginTop: 10 }}>
            {subtitle}
          </p>
        ) : null}
        <p className="tv-state-panel__message">{message}</p>
        <div
          className="tv-state-panel__actions"
          style={{ display: "flex", justifyContent: "center", flexWrap: "wrap" }}
        >
          {primaryLabel && onPrimary ? (
            <TvButton
              label={primaryLabel}
              variant="primary"
              defaultFocus
              onClick={onPrimary}
            />
          ) : null}
          {secondaryLabel && onSecondary ? (
            <div style={{ marginLeft: primaryLabel ? 16 : 0 }}>
              <TvButton
                label={secondaryLabel}
                variant="secondary"
                defaultFocus={!primaryLabel}
                onClick={onSecondary}
              />
            </div>
          ) : null}
          <div style={{ marginLeft: primaryLabel || secondaryLabel ? 16 : 0 }}>
            <TvButton
              label="Close"
              variant="secondary"
              defaultFocus={!primaryLabel && !secondaryLabel}
              onClick={onClose}
            />
          </div>
        </div>
      </div>
    </div>
  );
}

// Ephemeral password dialog: clears password immediately on submit and never persists it.
function JellyfinPasswordDialog({
  note,
  onSubmit,
  onConnected,
  onClose,
}: {
  note: string;
  onSubmit: (password: string) => Promise<boolean>;
  onConnected: () => void;
  onClose: () => void;
}): JSX.Element {
  const modalRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const { focusElement } = useTvFocus();

  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useBackHandler(() => {
    if (busy) return true;
    onClose();
    return true;
  }, true);

  useEffect(() => {
    const id = window.requestAnimationFrame(() => {
      focusElement(inputRef.current);
    });
    return () => window.cancelAnimationFrame(id);
  }, [focusElement]);

  const submit = useCallback(() => {
    if (!password || busy) return;
    const sent = password;
    setPassword("");
    setBusy(true);
    setError(null);

    void (async () => {
      try {
        const connected = await onSubmit(sent);
        if (connected) {
          onConnected();
        } else {
          setBusy(false);
        }
      } catch (err) {
        const message =
          err instanceof ApiError
            ? redactStreamUrls(err.message)
            : "Something went wrong while connecting playback.";
        setError(message);
        setBusy(false);
      }
    })();
  }, [busy, onConnected, onSubmit, password]);

  const handleFormSubmit = (event: FormEvent) => {
    event.preventDefault();
    submit();
  };

  return (
    <div className="tv-dialog-backdrop" role="dialog" aria-modal="true" aria-labelledby="jf-pass-title">
      <div ref={modalRef} className="tv-dialog" data-focus-trap="true">
        <h2 id="jf-pass-title" className="tv-dialog__title">
          Connect playback to Jellyfin
        </h2>
        <p className="tv-dialog__message">{note}</p>
        <form onSubmit={handleFormSubmit} style={{ marginTop: 28 }}>
          <div className="tv-field">
            <label htmlFor="jf-password-input" className="tv-field__label">
              Jellyfin password
            </label>
            <input
              ref={inputRef}
              id="jf-password-input"
              type="password"
              autoComplete="off"
              className="tv-input"
              data-focusable="true"
              data-focus-default="true"
              disabled={busy}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
            />
          </div>
          {error ? (
            <p style={{ margin: "0 0 16px", fontSize: 22, color: "var(--color-destructive)" }}>
              {error}
            </p>
          ) : null}
          <div className="tv-dialog__actions">
            <TvButton label="Close" variant="secondary" disabled={busy} onClick={onClose} />
            <TvButton
              label={busy ? "Connecting…" : "Connect"}
              variant="primary"
              disabled={!password || busy}
              onClick={submit}
            />
          </div>
        </form>
      </div>
    </div>
  );
}

interface ActivePlaybackViewProps {
  target: PlaybackTarget;
  plan: PlaybackPlan;
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  platform: PlatformAdapter;
  startPosition: number;
  qualityBitrate: number | null;
  onQualityChange: (nextQuality: number | null, positionSeconds: number) => void;
  onRetry: (positionSeconds: number) => void;
  onPlayNextEpisode: (seriesId: string, nextEpisodeId: string) => void;
  onClose: () => void;
}

function ActivePlaybackView({
  target,
  plan,
  signedIn,
  platform,
  startPosition,
  qualityBitrate,
  onQualityChange,
  onRetry,
  onPlayNextEpisode,
  onClose,
}: ActivePlaybackViewProps): JSX.Element {
  const { focusFirstInScope } = useTvFocus();

  const useTizenAvplay = useMemo(() => shouldUseTizenAvplay(platform.platform), [platform.platform]);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const subCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const hudRef = useRef<HTMLDivElement | null>(null);
  const drawerRef = useRef<HTMLDivElement | null>(null);
  const scrubberRef = useRef<HTMLButtonElement | null>(null);
  const upNextBtnRef = useRef<HTMLButtonElement | null>(null);

  const engineRef = useRef<PlaybackEngine | null>(null);
  const reporterRef = useRef<PlaybackReporter | null>(null);

  const [paused, setPaused] = useState(false);
  const [position, setPosition] = useState(startPosition);
  const [duration, setDuration] = useState(plan.durationSeconds);
  const [audioTracks, setAudioTracks] = useState<AudioTrackInfo[]>([]);
  const [subtitleTracks, setSubtitleTracks] = useState<SubtitleTrackInfo[]>([]);
  const [activeSubtitleText, setActiveSubtitleText] = useState<string | null>(null);

  const [started, setStarted] = useState(false);
  const [waiting, setWaiting] = useState(true);
  const [failedMessage, setFailedMessage] = useState<string | null>(null);

  const [controlsVisible, setControlsVisible] = useState(true);
  const [interactionTick, setInteractionTick] = useState(0);
  const [openDrawer, setOpenDrawer] = useState<DrawerPanel | null>(null);
  const [scrubberFocused, setScrubberFocused] = useState(false);
  const [upNext, setUpNext] = useState<UpNextEpisode | null>(null);

  const failed = failedMessage !== null;

  // Refs synced on render so engine callbacks and global key listeners always read fresh values.
  const pausedRef = useRef(paused);
  pausedRef.current = paused;
  const positionRef = useRef(position);
  positionRef.current = position;
  const durationRef = useRef(duration);
  durationRef.current = duration;
  const startedRef = useRef(started);
  startedRef.current = started;
  const failedRef = useRef(failed);
  failedRef.current = failed;
  const controlsVisibleRef = useRef(controlsVisible);
  controlsVisibleRef.current = controlsVisible;
  const openDrawerRef = useRef(openDrawer);
  openDrawerRef.current = openDrawer;
  const scrubberFocusedRef = useRef(scrubberFocused);
  scrubberFocusedRef.current = scrubberFocused;
  const upNextRef = useRef(upNext);
  upNextRef.current = upNext;
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  const onPlayNextRef = useRef(onPlayNextEpisode);
  onPlayNextRef.current = onPlayNextEpisode;

  const wakeOverlay = useCallback(() => {
    setControlsVisible(true);
    setInteractionTick((tick) => tick + 1);
  }, []);

  const [delayMs, setDelayMs] = useState(0);
  const delayRef = useRef(0);
  const refreshSubtitleOverlay = useCallback((seconds: number) => {
    const engine = engineRef.current;
    if (!engine) return;
    if (engine.supportsSubtitleDelay) seconds -= delayRef.current / 1000;
    setActiveSubtitleText(engine.getActiveSubtitleText(seconds));
    if (subCanvasRef.current) {
      engine.renderSubtitleCanvas(subCanvasRef.current, seconds);
    }
  }, []);

  const seekTo = useCallback(
    (targetSeconds: number) => {
      const next = clampSeekTarget(targetSeconds, durationRef.current);
      engineRef.current?.seekTo(next);
      setPosition(next);
      setWaiting(true);
      reporterRef.current?.onSeeked();
      refreshSubtitleOverlay(next);
      wakeOverlay();
    },
    [refreshSubtitleOverlay, wakeOverlay],
  );

  const seekBy = useCallback(
    (deltaSeconds: number) => {
      seekTo(positionRef.current + deltaSeconds);
    },
    [seekTo],
  );

  const setPausedState = useCallback(
    (shouldPause: boolean) => {
      setPaused(shouldPause);
      if (shouldPause) {
        engineRef.current?.pause();
      } else {
        engineRef.current?.play();
      }
      wakeOverlay();
    },
    [wakeOverlay],
  );

  const failPlayback = useCallback((message: string) => {
    if (failedRef.current) return;
    failedRef.current = true;
    reporterRef.current?.onFailed();
    setFailedMessage(redactStreamUrls(message));
    setOpenDrawer(null);
    setControlsVisible(false);
    setWaiting(false);
  }, []);

  // Inhibit TV screensaver while actively playing; restore on pause, failure, or unmount.
  useEffect(() => {
    platform.setScreenSaverEnabled(paused || failed);
    return () => {
      platform.setScreenSaverEnabled(true);
    };
  }, [platform, paused, failed]);

  // Pause & flush progress when the TV app moves to background.
  useEffect(() => {
    return platform.onLifecycleChange((foreground) => {
      if (!foreground) {
        setPaused(true);
        engineRef.current?.pause();
        reporterRef.current?.onBackground();
      }
    });
  }, [platform]);

  // Fetch next playable episode in background when playing a TV episode.
  useEffect(() => {
    setUpNext(null);
    if (target.kind !== "episode") return;
    const controller = new AbortController();
    void (async () => {
      try {
        const series = await TvApi.getSeries(signedIn.api, target.seriesId, controller.signal);
        if (!controller.signal.aborted) {
          setUpNext(findNextPlayableEpisode(series, target.episodeId));
        }
      } catch {
        // Up Next is opportunistic and must never interrupt playback.
      }
    })();
    return () => controller.abort();
  }, [signedIn.api, target]);

  // Instantiate PlaybackReporter and PlaybackEngine for this playSessionId.
  useEffect(() => {
    const reporter = new PlaybackReporter({
      initialPositionSeconds: startPosition,
      send: async (event, state, signal) => {
        await PlaybackApi.reportPlayback({
          playback: plan,
          event,
          state,
          fetchFn: signedIn.api.fetchFn,
          deviceName: platform.defaultDeviceName(),
          signal,
        });
      },
    });
    reporterRef.current = reporter;

    let engine: PlaybackEngine;
    try {
      engine = createPlaybackEngine({
        platform: platform.platform,
        videoElement: useTizenAvplay ? null : videoRef.current,
        fetchFn: signedIn.api.fetchFn,
        callbacks: {
          onReady: (dur) => {
            if (Number.isFinite(dur) && dur > 0 && durationRef.current <= 0) {
              durationRef.current = dur;
              setDuration(dur);
            }
          },
          onTimeUpdate: (pos, dur) => {
            if (Number.isFinite(dur) && dur > 0 && durationRef.current <= 0) {
              durationRef.current = dur;
              setDuration(dur);
            }
            reporter.onTick(pos);
            positionRef.current = pos;
            setPosition(pos);
            setWaiting(false);
            refreshSubtitleOverlay(pos);
          },
          onPausedChange: (isPaused) => {
            setPaused(isPaused);
            if (!isPaused) {
              startedRef.current = true;
              setStarted(true);
              setWaiting(false);
              reporter.start();
            }
            reporter.onPausedChanged(isPaused);
          },
          onBufferingChange: (buffering) => {
            setWaiting(buffering);
          },
          onTracksChange: (audio, subtitles) => {
            setAudioTracks(audio);
            setSubtitleTracks(subtitles);
          },
          onEnded: () => {
            if (!startedRef.current || !reporter.onEnded(durationRef.current)) {
              failPlayback("The stream ended before the title finished.");
              return;
            }
            const nextEp = upNextRef.current;
            if (nextEp) {
              onPlayNextRef.current(nextEp.seriesId, nextEp.episodeId);
            } else {
              onCloseRef.current();
            }
          },
          onError: (redactedMessage) => {
            failPlayback(redactedMessage);
          },
        },
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Could not start the video engine.";
      failPlayback(msg);
      return () => {
        reporter.stop();
        reporterRef.current = null;
      };
    }

    engineRef.current = engine;
    engine.load(plan.source, {
      startPositionSeconds: startPosition,
      isHls: plan.method !== "DirectPlay" || /\.m3u8(\?|$)/i.test(plan.source),
      externalSubtitles: plan.externalSubtitles,
    });

    return () => {
      engine.destroy();
      engineRef.current = null;
      reporter.stop();
      reporterRef.current = null;
    };
  }, [failPlayback, plan, platform, refreshSubtitleOverlay, signedIn.api.fetchFn, startPosition, useTizenAvplay]);

  // Auto-hide HUD after 4s while playing with drawers closed.
  useEffect(() => {
    if (!controlsVisible || paused || openDrawer !== null || !started || failed) return;
    const timer = window.setTimeout(() => {
      setControlsVisible(false);
    }, OVERLAY_AUTO_HIDE_MS);
    return () => window.clearTimeout(timer);
  }, [controlsVisible, failed, interactionTick, openDrawer, paused, started]);

  // Focus Play/Pause when HUD appears, or focus active drawer when opened.
  useEffect(() => {
    if (failed) return;
    if (openDrawer !== null) {
      const id = window.requestAnimationFrame(() => {
        focusFirstInScope(drawerRef.current);
      });
      return () => window.cancelAnimationFrame(id);
    }
    if (controlsVisible) {
      const id = window.requestAnimationFrame(() => {
        const active = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        if (!active || !hudRef.current?.contains(active)) {
          focusFirstInScope(hudRef.current);
        }
      });
      return () => window.cancelAnimationFrame(id);
    }
    return undefined;
  }, [controlsVisible, failed, focusFirstInScope, openDrawer]);

  // Handle Back key: drawer -> HUD -> exit player.
  useBackHandler(() => {
    if (failedRef.current) {
      onCloseRef.current();
      return true;
    }
    if (openDrawerRef.current !== null) {
      setOpenDrawer(null);
      wakeOverlay();
      return true;
    }
    if (controlsVisibleRef.current) {
      setControlsVisible(false);
      return true;
    }
    onCloseRef.current();
    return true;
  }, true);

  // Handle dedicated TV remote media keys.
  useMediaKeyHandler((key) => {
    if (failedRef.current) return false;
    switch (key) {
      case "Play":
        setPausedState(false);
        return true;
      case "Pause":
        setPausedState(true);
        return true;
      case "PlayPause":
        setPausedState(!pausedRef.current);
        return true;
      case "Stop":
        onCloseRef.current();
        return true;
      case "FastForward":
        seekBy(SEEK_STEP_SECONDS);
        return true;
      case "Rewind":
        seekBy(-SEEK_STEP_SECONDS);
        return true;
      default:
        return false;
    }
  }, true);

  // Intercept directional/Select keys when HUD is hidden, or Left/Right on focused scrubber.
  useEffect(() => {
    const onKeyDownCapture = (event: KeyboardEvent) => {
      if (failedRef.current || openDrawerRef.current !== null) return;
      const key = platform.mapKeyEvent(event);
      if (key === "Unknown" || key === "Back") return;

      if (!controlsVisibleRef.current) {
        if (key === "Left") {
          event.preventDefault();
          event.stopPropagation();
          seekBy(-SEEK_STEP_SECONDS);
          return;
        }
        if (key === "Right") {
          event.preventDefault();
          event.stopPropagation();
          seekBy(SEEK_STEP_SECONDS);
          return;
        }
        if (key === "Up" || key === "Down") {
          event.preventDefault();
          event.stopPropagation();
          wakeOverlay();
          return;
        }
        if (key === "Select") {
          const active = document.activeElement;
          if (upNextBtnRef.current && active === upNextBtnRef.current) {
            return;
          }
          event.preventDefault();
          event.stopPropagation();
          setPausedState(!pausedRef.current);
        }
        return;
      }

      if (scrubberFocusedRef.current && (key === "Left" || key === "Right")) {
        event.preventDefault();
        event.stopPropagation();
        seekBy(key === "Right" ? SEEK_STEP_SECONDS : -SEEK_STEP_SECONDS);
        return;
      }

      if (key === "Up" || key === "Down" || key === "Left" || key === "Right" || key === "Select") {
        setInteractionTick((tick) => tick + 1);
      }
    };

    window.addEventListener("keydown", onKeyDownCapture, true);
    return () => window.removeEventListener("keydown", onKeyDownCapture, true);
  }, [platform, seekBy, setPausedState, wakeOverlay]);

  const handleScrubberClick = (event: MouseEvent<HTMLButtonElement>) => {
    const rect = event.currentTarget.getBoundingClientRect();
    if (rect.width > 0 && duration > 0 && event.clientX > 0) {
      const fraction = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
      seekTo(fraction * duration);
    } else {
      setPausedState(!paused);
    }
  };

  const progressPercent =
    Number.isFinite(duration) && duration > 0 && Number.isFinite(position)
      ? Math.max(0, Math.min(100, (position / duration) * 100))
      : 0;
  const remaining =
    Number.isFinite(duration) && duration > 0 ? Math.max(0, duration - position) : Number.NaN;
  const modeStatus = playMethodStatus(plan.method);
  const showUpNextCard =
    upNext !== null && !failed && openDrawer === null && shouldShowUpNext(position, duration);

  const scrubberPointer = usePointerFocusHandlers(() => {
    setScrubberFocused(true);
    setInteractionTick((tick) => tick + 1);
  });
  const upNextPointer = usePointerFocusHandlers();

  return (
    <div
      style={{ position: "relative", width: "100%", height: "100%", background: "#000000" }}
      onMouseMove={() => {
        if (!failed) wakeOverlay();
      }}
    >
      {useTizenAvplay ? (
        <object
          id="av-player"
          type="application/avplayer"
          className="tv-player__video"
          aria-label="Video player"
        />
      ) : (
        <video ref={videoRef} className="tv-player__video" playsInline />
      )}

      <canvas ref={subCanvasRef} className="tv-player__sub-canvas" aria-hidden="true" />

      {activeSubtitleText && !failed ? (
        <div className="tv-player__sub-text" aria-live="polite">
          <span className="tv-player__sub-line">{activeSubtitleText}</span>
        </div>
      ) : null}

      {waiting && !paused && !failed ? (
        <div
          style={{
            position: "absolute",
            top: "50%",
            left: "50%",
            transform: "translate(-50%, -50%)",
            zIndex: 64,
            pointerEvents: "none",
          }}
        >
          <div className="tv-spinner" style={{ margin: 0 }} aria-label="Buffering" />
        </div>
      ) : null}

      {controlsVisible && !failed ? (
        <div ref={hudRef} className="tv-player__hud">
          <div className="tv-player__top">
            <div style={{ display: "flex", alignItems: "flex-start", minWidth: 0, flex: 1 }}>
              <TvButton label="Close" variant="secondary" onClick={onClose} />
              <div style={{ marginLeft: 24, minWidth: 0 }}>
                <h1
                  style={{
                    margin: 0,
                    fontSize: 40,
                    fontWeight: 700,
                    lineHeight: 1.15,
                    whiteSpace: "nowrap",
                    overflow: "hidden",
                    textOverflow: "ellipsis",
                  }}
                >
                  {plan.title || "Now Playing"}
                </h1>
                {plan.subtitle ? (
                  <p className="tv-page-subtitle" style={{ marginTop: 6 }}>
                    {plan.subtitle}
                  </p>
                ) : null}
              </div>
            </div>

            <div style={{ display: "flex", alignItems: "center", flexShrink: 0, marginLeft: 24 }}>
              <TvStatusPill status={modeStatus} />
              {plan.reason ? (
                <span
                  className="tv-pill tv-pill--neutral"
                  style={{ marginLeft: 12, maxWidth: 340, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
                >
                  {plan.reason}
                </span>
              ) : null}
            </div>
          </div>

          <div>
            <button
              ref={scrubberRef}
              type="button"
              data-focusable="true"
              aria-label="Seek timeline"
              onClick={handleScrubberClick}
              onBlur={() => setScrubberFocused(false)}
              {...scrubberPointer}
              style={{
                width: "100%",
                padding: "14px 10px",
                background: scrubberFocused ? "rgba(255, 255, 255, 0.08)" : "transparent",
                border: scrubberFocused
                  ? "2px solid #ffffff"
                  : "2px solid transparent",
                borderRadius: "var(--radius-md)",
                cursor: "pointer",
                outline: "none",
                display: "block",
              }}
            >
              <TvProgressBar percent={progressPercent} tone="signal" />
            </button>

            <div
              className="tabular-nums"
              style={{
                display: "flex",
                justifyContent: "space-between",
                marginTop: 8,
                padding: "0 10px",
                fontSize: 22,
                color: "var(--color-muted-foreground)",
              }}
            >
              <span style={{ color: "var(--color-foreground)", fontWeight: 600 }}>
                {formatClock(position)}
              </span>
              <span>
                {Number.isFinite(remaining)
                  ? `-${formatClock(remaining)} · ${formatClock(duration)}`
                  : formatClock(duration)}
              </span>
            </div>

            <div className="tv-player__controls">
              <div className="tv-player__controls-group">
                <TvButton
                  label="-10s"
                  variant="secondary"
                  onClick={() => seekBy(-SEEK_STEP_SECONDS)}
                />
                <TvButton
                  label={paused ? "Play" : "Pause"}
                  variant="primary"
                  defaultFocus
                  onClick={() => setPausedState(!paused)}
                />
                <TvButton
                  label="+10s"
                  variant="secondary"
                  onClick={() => seekBy(SEEK_STEP_SECONDS)}
                />
                {upNext ? (
                  <TvButton
                    label="Next Episode"
                    variant="secondary"
                    onClick={() => onPlayNextEpisode(upNext.seriesId, upNext.episodeId)}
                  />
                ) : null}
              </div>

              <div className="tv-player__controls-group">
                <TvButton
                  label="Audio"
                  variant="secondary"
                  onClick={() => {
                    wakeOverlay();
                    setOpenDrawer("audio");
                  }}
                />
                <TvButton
                  label="Subtitles"
                  variant="secondary"
                  onClick={() => {
                    wakeOverlay();
                    setOpenDrawer("subtitles");
                  }}
                />
                <TvButton
                  label={qualityButtonLabel(qualityBitrate)}
                  variant="secondary"
                  onClick={() => {
                    wakeOverlay();
                    setOpenDrawer("quality");
                  }}
                />
              </div>
            </div>
          </div>
        </div>
      ) : null}

      {showUpNextCard && upNext ? (
        <button
          ref={upNextBtnRef}
          type="button"
          data-focusable="true"
          className="tv-row-item"
          onClick={() => onPlayNextEpisode(upNext.seriesId, upNext.episodeId)}
          {...upNextPointer}
          style={{
            position: "absolute",
            right: "var(--overscan-x)",
            bottom: controlsVisible ? 220 : "var(--overscan-y)",
            width: 480,
            marginBottom: 0,
            zIndex: 66,
            background: "rgba(20, 20, 22, 0.94)",
          }}
        >
          <div style={{ minWidth: 0, paddingRight: 16 }}>
            <div
              style={{
                fontSize: 22,
                fontWeight: 700,
                color: "var(--color-foreground)",
                whiteSpace: "nowrap",
                overflow: "hidden",
                textOverflow: "ellipsis",
              }}
            >
              {formatUpNextLabel(upNext)}
            </div>
            <div style={{ marginTop: 4, fontSize: 19, fontWeight: 600, color: "var(--color-signal)" }}>
              Play next episode
            </div>
          </div>
          <span className="tv-pill tv-pill--signal">Next</span>
        </button>
      ) : null}

      {openDrawer !== null && !failed ? (
        <PlayerDrawer
          drawerRef={drawerRef}
          panel={openDrawer}
          audioTracks={audioTracks}
          subtitleTracks={subtitleTracks}
          qualityBitrate={qualityBitrate}
          onSelectAudio={(trackId) => {
            engineRef.current?.selectAudioTrack(trackId);
            setOpenDrawer(null);
            wakeOverlay();
          }}
          delayMs={engineRef.current?.supportsSubtitleDelay ? delayMs : null}
          onDelay={value => {
            delayRef.current = Math.max(-10000, Math.min(10000, value));
            setDelayMs(delayRef.current);
            refreshSubtitleOverlay(positionRef.current);
          }}
          onSelectSubtitle={(trackId) => {
            engineRef.current?.selectSubtitleTrack(trackId);
            refreshSubtitleOverlay(positionRef.current);
            setOpenDrawer(null);
            wakeOverlay();
          }}
          onSelectQuality={(nextBitrate) => {
            setOpenDrawer(null);
            if (nextBitrate !== qualityBitrate) {
              const currentPos = reporterRef.current?.positionSeconds() ?? positionRef.current;
              onQualityChange(nextBitrate, currentPos);
            } else {
              wakeOverlay();
            }
          }}
          onClose={() => {
            setOpenDrawer(null);
            wakeOverlay();
          }}
        />
      ) : null}

      {failed ? (
        <PlayerNoticeView
          title={
            qualityBitrate === null
              ? "This file did not play on this TV"
              : "The converted stream did not play"
          }
          message={
            qualityBitrate === null
              ? `${failedMessage ?? "Playback failed."} Jellyfin can convert it to a compatible stream (8 Mbps).`
              : `${failedMessage ?? "Playback failed."} Check that this TV can reach Jellyfin, then try again.`
          }
          tone="error"
          primaryLabel={qualityBitrate === null ? "Play converted stream (8 Mbps)" : "Try again"}
          onPrimary={() => {
            const pos = reporterRef.current?.positionSeconds() ?? positionRef.current;
            if (qualityBitrate === null) {
              onQualityChange(CONVERTED_FALLBACK_BITRATE, pos);
            } else {
              onRetry(pos);
            }
          }}
          secondaryLabel={qualityBitrate === null ? "Try again" : undefined}
          onSecondary={
            qualityBitrate === null
              ? () => {
                  const pos = reporterRef.current?.positionSeconds() ?? positionRef.current;
                  onRetry(pos);
                }
              : undefined
          }
          onClose={onClose}
        />
      ) : null}
    </div>
  );
}

interface DrawerOptionItem {
  key: string;
  label: string;
  badge?: string;
  selected: boolean;
  onSelect: () => void;
}

function PlayerDrawer({
  drawerRef,
  panel,
  audioTracks,
  subtitleTracks,
  qualityBitrate,
  onSelectAudio,
  delayMs,
  onDelay,
  onSelectSubtitle,
  onSelectQuality,
  onClose,
}: {
  drawerRef: RefObject<HTMLDivElement>;
  panel: DrawerPanel;
  audioTracks: AudioTrackInfo[];
  subtitleTracks: SubtitleTrackInfo[];
  qualityBitrate: number | null;
  onSelectAudio: (id: string) => void;
  delayMs: number | null;
  onDelay: (value: number) => void;
  onSelectSubtitle: (id: string | null) => void;
  onSelectQuality: (maxBitrate: number | null) => void;
  onClose: () => void;
}): JSX.Element {
  const pointer = usePointerFocusHandlers();

  const title =
    panel === "audio" ? "Audio" : panel === "subtitles" ? "Subtitles" : "Quality";

  const options: DrawerOptionItem[] = [];
  if (panel === "audio") {
    for (const track of audioTracks) {
      options.push({
        key: track.id,
        label: track.label,
        badge: track.language ? track.language.toUpperCase() : undefined,
        selected: track.selected,
        onSelect: () => onSelectAudio(track.id),
      });
    }
  } else if (panel === "subtitles") {
    const anySelected = subtitleTracks.some((t) => t.selected);
    options.push({
      key: "off",
      label: "Off",
      selected: !anySelected,
      onSelect: () => onSelectSubtitle(null),
    });
    if (anySelected && delayMs !== null) {
      options.push(
        { key: "earlier", label: "Earlier (−250 ms)", selected: false, onSelect: () => onDelay(delayMs - 250) },
        { key: "later", label: "Later (+250 ms)", selected: false, onSelect: () => onDelay(delayMs + 250) },
        { key: "reset", label: "Reset delay (" + delayMs + " ms)", selected: false, onSelect: () => onDelay(0) },
      );
    }
    for (const track of subtitleTracks) {
      options.push({
        key: track.id,
        label: track.label,
        badge: track.codec ? track.codec.toUpperCase() : undefined,
        selected: track.selected,
        onSelect: () => onSelectSubtitle(track.id),
      });
    }
  } else {
    for (const opt of PLAYBACK_QUALITY_OPTIONS) {
      options.push({
        key: opt.shortLabel,
        label: opt.label,
        selected: opt.maxBitrate === qualityBitrate,
        onSelect: () => onSelectQuality(opt.maxBitrate),
      });
    }
  }

  const defaultIdx = Math.max(
    0,
    options.findIndex((o) => o.selected),
  );

  return (
    <div
      style={{
        position: "absolute",
        top: 0,
        right: 0,
        bottom: 0,
        left: 0,
        background: "rgba(0, 0, 0, 0.52)",
        zIndex: 69,
      }}
    >
      <div
        ref={drawerRef}
        className="tv-player__drawer"
        role="dialog"
        aria-modal="true"
        aria-label={title}
        data-focus-trap="true"
      >
        <div
          style={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            marginBottom: 28,
          }}
        >
          <h2 style={{ margin: 0, fontSize: 36, fontWeight: 700 }}>{title}</h2>
          <TvButton label="Close" variant="ghost" onClick={onClose} />
        </div>

        {options.length === 0 ? (
          <p className="tv-page-subtitle">Default audio track is active.</p>
        ) : (
          <div>
            {options.map((opt, idx) => (
              <button
                key={opt.key}
                type="button"
                data-focusable="true"
                data-focus-default={idx === defaultIdx ? "true" : undefined}
                className="tv-row-item"
                onClick={opt.onSelect}
                {...pointer}
                style={{
                  borderColor: opt.selected ? "var(--color-foreground)" : undefined,
                }}
              >
                <span style={{ fontSize: 24, fontWeight: opt.selected ? 700 : 500 }}>
                  {opt.label}
                </span>
                <span style={{ display: "inline-flex", alignItems: "center", marginLeft: 12 }}>
                  {opt.badge ? (
                    <span className="tv-pill tv-pill--neutral" style={{ marginRight: opt.selected ? 10 : 0 }}>
                      {opt.badge}
                    </span>
                  ) : null}
                  {opt.selected ? <span className="tv-pill tv-pill--signal">Active</span> : null}
                </span>
              </button>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
