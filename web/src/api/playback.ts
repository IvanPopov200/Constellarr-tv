// Ported from app/src/main/java/app/constellarr/tv/core/api/PlaybackApi.kt,
// extended with a 4-tier Smart TV DeviceProfile for LG webOS & Samsung Tizen:
//   1. Direct Play (original file untouched)
//   2. Client-side subtitles (SRT/WebVTT overlay + worker-decoded Blu-ray PGS bitmap canvas)
//   3. Direct Stream / Remux (video copied bit-for-bit; audio-only transcode or DV MKV->fMP4 remux)
//   4. Explicit full video transcode (only after user confirmation or quality drawer choice)

import { type ApiClient, collectHeaders, createTimeoutSignal, type FetchLike } from "./client";
import { ApiError, encodeUriComponentStrict, isAbortError } from "./types";
import type { TargetPlatform } from "../platform/types";

export type PlaybackTarget =
  | { kind: "movie"; id: string }
  | { kind: "episode"; seriesId: string; episodeId: string };

export interface JellyfinSession {
  serverURL: string;
  userId: string;
  accessToken: string;
}

export type PlayMethod = "DirectPlay" | "DirectStream" | "Transcode";

export interface ExternalSubtitle {
  uri: string;
  label: string;
  codec: string;
  index: number;
}

export interface PlaybackPlan {
  session: JellyfinSession;
  itemId: string;
  mediaSourceId: string;
  playSessionId: string;
  method: PlayMethod;
  /** Human-readable reason when DirectStream or Transcode is selected (e.g. audio conversion). */
  reason: string | null;
  source: string;
  externalSubtitles: ExternalSubtitle[];
  title: string;
  subtitle: string | null;
  artworkUrl: string;
  durationSeconds: number;
  resumeSeconds: number;
}

export interface PlaybackReportState {
  positionSeconds: number;
  paused: boolean;
  failed?: boolean;
}

export type PlaybackEvent = "Start" | "Progress" | "Stopped";

export type PlaybackSupport = "Supported" | "Unsupported" | "Forbidden";

export interface SmartTvCodecCapabilities {
  platform: TargetPlatform;
  supportsHevc: boolean;
  supportsAv1: boolean;
  supportsVp9: boolean;
  supportsAc3: boolean;
  supportsEac3: boolean;
  supportsDts: boolean;
  supportsDolbyVisionInMp4: boolean;
  supportsMkvContainer: boolean;
  /** When true, advertise external Blu-ray PGS subtitles for worker-decoded canvas rendering. */
  allowClientPgsSubtitles: boolean;
  /** When true, Jellyfin may remux container or transcode audio while keeping video untouched (-c:v copy). */
  allowDirectStreamRemux: boolean;
}

export const JELLYFIN_CLEARTEXT_MESSAGE =
  "Your server reaches Jellyfin without encryption; ask the owner to use HTTPS.";

export function isJellyfinCleartext(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409 && error.errorCode === "jellyfin_cleartext";
}

export function isPasswordRequired(error: unknown): boolean {
  return error instanceof ApiError && error.booleanFlag("passwordRequired");
}

export function isConversionRequired(error: unknown): boolean {
  return error instanceof ApiError && error.booleanFlag("conversionRequired");
}

interface JellyfinMediaStream {
  Type?: string | null;
  Index?: number;
  IsExternal?: boolean;
  IsExternalUrl?: boolean | null;
  DeliveryMethod?: string | null;
  DeliveryUrl?: string | null;
  Codec?: string | null;
  DisplayTitle?: string | null;
  Profile?: string | null;
  BitDepth?: number | null;
  VideoRangeType?: string | null;
}

interface JellyfinMediaSource {
  Id?: string;
  Container?: string | null;
  VideoType?: string | null;
  TranscodingUrl?: string | null;
  SupportsDirectPlay?: boolean;
  SupportsDirectStream?: boolean;
  TranscodeReasons?: string[];
  MediaStreams?: JellyfinMediaStream[];
}

interface JellyfinPlaybackInfoResponse {
  MediaSources?: JellyfinMediaSource[];
  PlaySessionId?: string | null;
  ErrorCode?: string | null;
}

interface JellyfinItemDetail {
  Name?: string | null;
  SeriesName?: string | null;
  ParentIndexNumber?: number | null;
  IndexNumber?: number | null;
  RunTimeTicks?: number | null;
  UserData?: { PlaybackPositionTicks?: number | null } | null;
}

const TICKS_PER_SECOND = 10_000_000;
const LEGACY_API_KEY_REGEX = /([?&])api_?key=/i;

const PLAYBACK_EVENT_PATH: Record<PlaybackEvent, string> = {
  Start: "/Sessions/Playing",
  Progress: "/Sessions/Playing/Progress",
  Stopped: "/Sessions/Playing/Stopped",
};

function itemPath(target: PlaybackTarget): string {
  if (target.kind === "movie") {
    return `/movies/${encodeUriComponentStrict(target.id)}/playback`;
  }
  return `/tv/${encodeUriComponentStrict(target.seriesId)}/episodes/${encodeUriComponentStrict(target.episodeId)}/playback`;
}

function jellyfinUrl(base: string, path: string, query: Record<string, string> = {}): string {
  const parts: string[] = [];
  for (const [k, v] of Object.entries(query)) {
    parts.push(`${encodeUriComponentStrict(k)}=${encodeUriComponentStrict(v)}`);
  }
  return parts.length === 0 ? `${base}${path}` : `${base}${path}?${parts.join("&")}`;
}

// Jellyfin 12+ requires ApiKey; rewrite legacy api_key query params if returned by TranscodingUrl.
export function withApiKey(address: string, token: string): string {
  if (LEGACY_API_KEY_REGEX.test(address)) {
    return address.replace(LEGACY_API_KEY_REGEX, "$1ApiKey=");
  }
  const sep = address.includes("?") ? "&" : "?";
  return `${address}${sep}ApiKey=${encodeUriComponentStrict(token)}`;
}

function episodeCode(season?: number | null, episode?: number | null): string {
  if (season == null || episode == null) return "";
  return `S${String(season).padStart(2, "0")}E${String(episode).padStart(2, "0")}`;
}

export function detectSmartTvCapabilities(
  platform: TargetPlatform,
  overrides: Partial<SmartTvCodecCapabilities> = {},
): SmartTvCodecCapabilities {
  let probeVideo: ((mime: string) => boolean) = () => false;
  if (typeof document !== "undefined") {
    const el = document.createElement("video");
    if (typeof el.canPlayType === "function") {
      probeVideo = (mime: string) => el.canPlayType(mime) !== "";
    }
  }

  const isTizen = platform === "tizen";
  const isWebos = platform === "webos";

  const defaults: SmartTvCodecCapabilities = {
    platform,
    supportsHevc: isTizen || isWebos || probeVideo('video/mp4; codecs="hvc1.1.6.L120.90"'),
    supportsAv1: probeVideo('video/mp4; codecs="av01.0.08M.08"'),
    supportsVp9: isTizen || isWebos || probeVideo('video/webm; codecs="vp9"'),
    supportsAc3: isTizen || isWebos || probeVideo('audio/mp4; codecs="ac-3"'),
    supportsEac3: isTizen || isWebos || probeVideo('audio/mp4; codecs="ec-3"'),
    // Samsung dropped DTS across models; LG 2023+ supports DTS via hardware detection at runtime.
    supportsDts: false,
    supportsDolbyVisionInMp4: isWebos,
    supportsMkvContainer: isTizen || isWebos,
    allowClientPgsSubtitles: true,
    allowDirectStreamRemux: true,
  };

  return { ...defaults, ...overrides };
}

export function buildSmartTvDeviceProfile(
  caps: SmartTvCodecCapabilities,
  options: { allowVideoTranscode: boolean; maxBitrate?: number; excludeMkvDirectPlay?: boolean },
): Record<string, unknown> {
  const maxBitrate = options.maxBitrate ?? 120_000_000;
  const videoCodecs = ["h264"];
  if (caps.supportsHevc) videoCodecs.push("hevc");
  if (caps.supportsVp9) videoCodecs.push("vp9");
  if (caps.supportsAv1) videoCodecs.push("av1");

  const audioCodecs = ["aac", "mp3", "flac", "pcm", "opus"];
  if (caps.supportsAc3) audioCodecs.push("ac3");
  if (caps.supportsEac3) audioCodecs.push("eac3");
  if (caps.supportsDts) audioCodecs.push("dts", "dca");

  const allowMkv = caps.supportsMkvContainer && options.excludeMkvDirectPlay !== true;
  const directContainers = allowMkv ? "mkv,mp4,m4v,mov,webm,ts" : "mp4,m4v,mov,webm,ts";

  const subtitleProfiles: Array<Record<string, string>> = [
    { Format: "vtt", Method: "External" },
    { Format: "srt", Method: "External" },
    { Format: "subrip", Method: "External" },
  ];
  if (caps.allowClientPgsSubtitles) {
    // Worker-decoded Blu-ray PGS bitmaps render on a 1080p-capped canvas without server burn-in.
    subtitleProfiles.push(
      { Format: "pgssub", Method: "External" },
      { Format: "pgs", Method: "External" },
    );
  }

  const codecProfiles: Array<Record<string, unknown>> = [
    // Smart TV silicon cannot hardware-decode 10-bit H.264 (Hi10P).
    {
      Type: "Video",
      Codec: "h264",
      Conditions: [
        {
          Condition: "LessThanEqual",
          Property: "VideoBitDepth",
          Value: "8",
          IsRequired: true,
        },
      ],
    },
  ];

  // Devices without Dolby Vision support (e.g. Samsung Tizen) cannot display single-layer
  // DV Profile 5 (`DOVI`), which has no HDR10 fallback layer; route it to explicit conversion.
  if (caps.supportsHevc && !caps.supportsDolbyVisionInMp4) {
    codecProfiles.push({
      Type: "Video",
      Codec: "hevc",
      Conditions: [
        {
          Condition: "NotEquals",
          Property: "VideoRangeType",
          Value: "DOVI",
          IsRequired: false,
        },
      ],
    });
  }

  // Note: Do not attach VideoRangeType rules to ContainerProfiles; Jellyfin StreamBuilder maps
  // VideoRangeType failures to VideoRangeTypeNotSupported (forcing video transcode instead of
  // DirectStream remux). For LG webOS DV-in-MKV, loadPlayback renegotiates with
  // excludeMkvDirectPlay: true so Jellyfin emits ContainerNotSupported (lossless -c:v copy).
  const containerProfiles: Array<Record<string, unknown>> = [];

  const transcodeAudio = caps.supportsEac3 ? "eac3,ac3,aac" : caps.supportsAc3 ? "ac3,aac" : "aac";
  const transcodeVideo = options.allowVideoTranscode
    ? caps.supportsHevc
      ? "h264,hevc"
      : "h264"
    : videoCodecs.join(",");

  const transcodingProfiles: Array<Record<string, unknown>> =
    options.allowVideoTranscode || caps.allowDirectStreamRemux
      ? [
          {
            Container: "mp4",
            Type: "Video",
            VideoCodec: transcodeVideo,
            AudioCodec: transcodeAudio,
            Protocol: "hls",
            Context: "Streaming",
            MaxAudioChannels: "6",
            MinSegments: 1,
            BreakOnNonKeyFrames: true,
            CopyTimestamps: true,
          },
        ]
      : [];

  return {
    Name: `Constellarr TV (${caps.platform})`,
    MaxStaticBitrate: maxBitrate,
    MaxStreamingBitrate: maxBitrate,
    DirectPlayProfiles: [
      {
        Type: "Video",
        Container: directContainers,
        VideoCodec: videoCodecs.join(","),
        AudioCodec: audioCodecs.join(","),
      },
    ],
    TranscodingProfiles: transcodingProfiles,
    ContainerProfiles: containerProfiles,
    CodecProfiles: codecProfiles,
    SubtitleProfiles: subtitleProfiles,
  };
}

function forcedTranscodeProfileBody(userId: string, maxBitrate: number): Record<string, unknown> {
  return {
    UserId: userId,
    MaxStreamingBitrate: maxBitrate,
    EnableDirectPlay: false,
    EnableDirectStream: false,
    EnableTranscoding: true,
    DeviceProfile: {
      Name: "Constellarr",
      MaxStreamingBitrate: maxBitrate,
      MaxStaticBitrate: maxBitrate,
      DirectPlayProfiles: [],
      TranscodingProfiles: [
        {
          Container: "ts",
          Type: "Video",
          VideoCodec: "h264",
          AudioCodec: "aac",
          Protocol: "hls",
          Context: "Streaming",
          MaxAudioChannels: "2",
          MinSegments: 1,
          BreakOnNonKeyFrames: true,
        },
      ],
      ContainerProfiles: [],
      CodecProfiles: [],
      SubtitleProfiles: [],
    },
  };
}

function mapSetupFailure(step: "session" | "item", error: unknown): never {
  if (isAbortError(error)) throw error;
  if (!(error instanceof ApiError) || error.kind === "Network" || error.kind === "Redirected") {
    throw error;
  }
  if (isJellyfinCleartext(error)) {
    throw new ApiError("Invalid", JELLYFIN_CLEARTEXT_MESSAGE, 409, { code: "jellyfin_cleartext" });
  }
  if (step === "session" && isPasswordRequired(error)) {
    throw new ApiError(
      "Invalid",
      "Quick Connect is off on your Jellyfin server, so Constellarr needs your Jellyfin password once to start playback for your account. Constellarr does not keep it.",
      409,
      { passwordRequired: true },
    );
  }
  if (error.errorCode === "device_token_required") {
    throw new ApiError("Forbidden", "Playback requires a device sign-in. Sign out and use a pairing code or your account.", 403);
  }
  if (step === "session" && error.status === 409) {
    throw new ApiError(
      "Invalid",
      "Your account is not linked to a Jellyfin user, or Jellyfin is not connected. Ask an administrator to check the Jellyfin connection in Constellarr.",
      409,
    );
  }
  if (error.kind === "NotFound") {
    const msg =
      step === "item"
        ? "Jellyfin does not have this title yet."
        : "This Constellarr server cannot hand playback to this device yet. Update Constellarr.";
    throw new ApiError("NotFound", msg, 404);
  }
  if (error.kind === "Unauthorized") {
    throw new ApiError(
      "Unauthorized",
      "Constellarr no longer accepts this device. Connect again with a new device token.",
      error.status,
    );
  }
  if (error.kind === "Forbidden") {
    throw new ApiError(
      "Forbidden",
      "Your account is not allowed to play from the library.",
      error.status,
    );
  }
  if (step === "session" && error.status === 502) {
    throw new ApiError(error.kind, "Constellarr could not reach Jellyfin. Try again later.", error.status);
  }
  throw new ApiError(
    error.kind,
    `Constellarr answered ${error.status} while getting the stream ready.`,
    error.status,
  );
}

async function jellyfinRequest(params: {
  session: JellyfinSession;
  fetchFn: FetchLike;
  appVersion: string;
  deviceName: string;
  method: "GET" | "POST";
  path: string;
  query?: Record<string, string>;
  body?: Record<string, unknown>;
  signal?: AbortSignal;
}): Promise<string> {
  const base = params.session.serverURL.replace(/\/+$/, "");
  const address = jellyfinUrl(base, params.path, params.query);
  // Omit DeviceId so Jellyfin keeps the device that Constellarr registered this token under.
  const authHeader = `MediaBrowser Client="Constellarr", Device="${params.deviceName}", Version="${params.appVersion}", Token="${params.session.accessToken}"`;

  const headers: Record<string, string> = {
    Authorization: authHeader,
    "X-Emby-Authorization": authHeader,
    Accept: "application/json",
  };
  const init: RequestInit = {
    method: params.method,
    headers,
    redirect: "manual",
  };
  if (params.method === "POST") {
    headers["Content-Type"] = "application/json; charset=utf-8";
    init.body = JSON.stringify(params.body ?? {});
  }

  const { signal, cleanup, didTimeout } = createTimeoutSignal(15_000, params.signal);
  init.signal = signal;

  let res: Response;
  try {
    res = await params.fetchFn(address, init);
  } catch (err) {
    cleanup();
    if (isAbortError(err) && !didTimeout() && params.signal?.aborted) {
      throw err;
    }
    throw new ApiError(
      "Network",
      "Jellyfin could not be reached. Check that this device can reach your Jellyfin server.",
    );
  }

  if (res.type === "opaqueredirect" || (res.status >= 300 && res.status <= 399)) {
    cleanup();
    throw new ApiError(
      "Redirected",
      "Jellyfin redirected the request, and the app does not send your Jellyfin sign-in on. Check the Jellyfin address set in Constellarr and any proxy or sign-in page in front of Jellyfin.",
      res.status,
    );
  }

  let bodyText = "";
  try {
    bodyText = await res.text();
  } catch (err) {
    cleanup();
    if (isAbortError(err) && !didTimeout() && params.signal?.aborted) {
      throw err;
    }
    throw new ApiError(
      "Network",
      "Jellyfin could not be reached. Check that this device can reach your Jellyfin server.",
    );
  } finally {
    cleanup();
  }

  if (res.status === 401) {
    throw new ApiError(
      "Unauthorized",
      "Jellyfin no longer accepts the sign-in Constellarr gave this device. Try again to get a new one.",
      401,
      null,
      collectHeaders(res.headers),
    );
  }
  if (res.status < 200 || res.status > 299) {
    const kind = res.status === 404 ? "NotFound" : "Server";
    throw new ApiError(kind, `Jellyfin answered ${res.status}.`, res.status);
  }
  return bodyText;
}

function isDolbyVisionMkvSource(source: JellyfinMediaSource): boolean {
  const container = (source.Container ?? "").toLowerCase();
  const isMkv = container.split(",").some((part) => part.trim() === "mkv" || part.trim() === "matroska");
  if (!isMkv) return false;
  return (source.MediaStreams ?? []).some(
    (s) => s.Type === "Video" && /^DOVI/i.test((s.VideoRangeType ?? "").trim()),
  );
}

const KNOWN_SUBTITLE_EXTENSIONS = new Set([
  "vtt",
  "webvtt",
  "srt",
  "subrip",
  "pgs",
  "pgssub",
  "sup",
  "ass",
  "ssa",
  "vobsub",
  "dvdsub",
]);

function deliveredSubtitleCodec(rawCodec: string, deliveryUrl?: string | null): string {
  const trimmed = deliveryUrl?.trim();
  if (trimmed) {
    const withoutQuery = trimmed.split(/[?#]/, 1)[0] ?? "";
    const extMatch = /\.([a-z0-9]+)$/i.exec(withoutQuery);
    const ext = extMatch?.[1]?.toLowerCase() ?? "";
    if (KNOWN_SUBTITLE_EXTENSIONS.has(ext)) {
      return ext;
    }
  }
  return rawCodec;
}

function resolveSubtitleDeliveryUri(
  jellyfinBase: string,
  deliveryUrl: string,
  isExternalUrl: boolean,
  accessToken: string,
): string | null {
  const trimmed = deliveryUrl.trim();
  if (!trimmed) return null;

  // Never attach Jellyfin credentials to third-party remote subtitle hosts.
  if (isExternalUrl) {
    return /^https?:\/\//i.test(trimmed) ? trimmed : null;
  }

  // Relative Jellyfin path (reject protocol-relative "//evil.example/...").
  if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(trimmed)) {
    if (trimmed.startsWith("//")) return null;
    const path = trimmed.startsWith("/") ? trimmed : `/${trimmed}`;
    return withApiKey(`${jellyfinBase}${path}`, accessToken);
  }

  if (!/^https?:\/\//i.test(trimmed)) return null;

  try {
    const baseOrigin = new URL(jellyfinBase).origin;
    const targetOrigin = new URL(trimmed).origin;
    if (targetOrigin === baseOrigin) {
      return withApiKey(trimmed, accessToken);
    }
    // Cross-origin absolute URL: never forward Jellyfin accessToken.
    return trimmed;
  } catch {
    return null;
  }
}

function classifyDirectStreamReasons(reasons: string[]): { videoTranscodeNeeded: boolean; label: string | null } {
  if (reasons.length === 0) return { videoTranscodeNeeded: false, label: null };
  const videoReasons = new Set([
    "ContainerBitrateExceedsLimit",
    "VideoCodecNotSupported",
    "VideoProfileNotSupported",
    "VideoLevelNotSupported",
    "VideoBitDepthNotSupported",
    "VideoRangeTypeNotSupported",
    "VideoBitrateNotSupported",
    "VideoResolutionNotSupported",
    "VideoFramerateNotSupported",
    "AnamorphicVideoNotSupported",
    "InterlacedVideoNotSupported",
    "SubtitleCodecNotSupported",
    "DirectPlayError",
    "UnknownVideoStreamInfo",
  ]);
  const videoTranscodeNeeded = reasons.some((r) => videoReasons.has(r));
  return { videoTranscodeNeeded, label: reasons.join(", ") };
}

export interface LoadPlaybackOptions {
  client: ApiClient;
  target: PlaybackTarget;
  mayReach: (serverUrl: string) => Promise<boolean>;
  capabilities: SmartTvCodecCapabilities;
  maxBitrate?: number | null;
  allowVideoTranscode?: boolean;
  appVersion?: string;
  deviceName?: string;
  signal?: AbortSignal;
}

export const PlaybackApi = {
  async connectPlayback(client: ApiClient, password: string): Promise<void> {
    try {
      await client.postVoid("/playback/session", { password });
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.status === 400) {
          throw new ApiError("Invalid", "Jellyfin did not accept that password.", 400);
        }
        if (error.kind === "RateLimited") {
          throw new ApiError(
            "RateLimited",
            "Too many wrong passwords. Wait a few minutes, then try again.",
            429,
          );
        }
      }
      mapSetupFailure("session", error);
    }
  },

  async checkPlaybackSupport(client: ApiClient, signal?: AbortSignal): Promise<PlaybackSupport> {
    try {
      await client.get<JellyfinSession>("/playback/session", { signal });
      return "Supported";
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.kind === "Network") throw error;
        if (error.kind === "NotFound") return "Unsupported";
        if (error.kind === "Forbidden") return "Forbidden";
        return "Supported";
      }
      throw error;
    }
  },

  async loadPlayback(options: LoadPlaybackOptions): Promise<PlaybackPlan> {
    const appVersion = options.appVersion ?? __CONSTELLARR_APP_VERSION__;
    const deviceName = options.deviceName ?? "Constellarr TV";

    let session: JellyfinSession;
    try {
      session = await options.client.get<JellyfinSession>("/playback/session", {
        signal: options.signal,
      });
    } catch (e) {
      mapSetupFailure("session", e);
    }

    let itemId: string;
    try {
      const res = await options.client.get<{ itemId: string }>(itemPath(options.target), {
        signal: options.signal,
      });
      itemId = res.itemId;
    } catch (e) {
      mapSetupFailure("item", e);
    }

    if (!(await options.mayReach(session.serverURL))) {
      throw new ApiError(
        "Invalid",
        "Playback did not start, because Jellyfin's address in Constellarr is unencrypted http:// across the internet. Ask an administrator to give Jellyfin an https:// address in Constellarr.",
        0,
      );
    }

    const base = session.serverURL.replace(/\/+$/, "");
    const encodedId = encodeUriComponentStrict(itemId);
    const userQuery = { userId: session.userId };
    const forcedTranscode = options.maxBitrate != null;
    const allowVideoTranscode = forcedTranscode || options.allowVideoTranscode === true;

    const makePlaybackBody = (excludeMkvDirectPlay: boolean) =>
      forcedTranscode
        ? forcedTranscodeProfileBody(session.userId, options.maxBitrate!)
        : {
            UserId: session.userId,
            MediaSourceId: itemId,
            EnableDirectPlay: true,
            EnableDirectStream: options.capabilities.allowDirectStreamRemux,
            EnableTranscoding: allowVideoTranscode || options.capabilities.allowDirectStreamRemux,
            SubtitleStreamIndex: -1,
            DeviceProfile: buildSmartTvDeviceProfile(options.capabilities, {
              allowVideoTranscode,
              excludeMkvDirectPlay,
            }),
          };

    const [itemRaw, infoRaw] = await Promise.all([
      jellyfinRequest({
        session,
        fetchFn: options.client.fetchFn,
        appVersion,
        deviceName,
        method: "GET",
        path: `/Items/${encodedId}`,
        query: userQuery,
        signal: options.signal,
      }),
      jellyfinRequest({
        session,
        fetchFn: options.client.fetchFn,
        appVersion,
        deviceName,
        method: "POST",
        path: `/Items/${encodedId}/PlaybackInfo`,
        query: userQuery,
        body: makePlaybackBody(false),
        signal: options.signal,
      }),
    ]);

    let item: JellyfinItemDetail;
    let info: JellyfinPlaybackInfoResponse;
    try {
      item = JSON.parse(itemRaw) as JellyfinItemDetail;
      info = JSON.parse(infoRaw) as JellyfinPlaybackInfoResponse;
    } catch {
      throw new ApiError("Server", "Jellyfin sent an answer the app could not read.");
    }

    let source = info.MediaSources?.[0];
    let playSessionId = info.PlaySessionId;
    if (info.ErrorCode || !source || !playSessionId) {
      throw new ApiError("Server", "Jellyfin has no playable file for this title.");
    }

    // LG webOS plays Dolby Vision reliably in MP4/fMP4 HLS but not MKV.
    // Re-negotiate without MKV in DirectPlayProfiles so Jellyfin emits ContainerNotSupported
    // and performs a lossless video-copy (-c:v copy) DirectStream remux into fMP4 HLS.
    if (
      !forcedTranscode &&
      options.capabilities.supportsDolbyVisionInMp4 &&
      options.capabilities.allowDirectStreamRemux &&
      source.SupportsDirectPlay !== false &&
      !source.TranscodingUrl &&
      isDolbyVisionMkvSource(source)
    ) {
      const remuxRaw = await jellyfinRequest({
        session,
        fetchFn: options.client.fetchFn,
        appVersion,
        deviceName,
        method: "POST",
        path: `/Items/${encodedId}/PlaybackInfo`,
        query: userQuery,
        body: makePlaybackBody(true),
        signal: options.signal,
      });
      try {
        const remuxInfo = JSON.parse(remuxRaw) as JellyfinPlaybackInfoResponse;
        if (!remuxInfo.ErrorCode && remuxInfo.MediaSources?.[0] && remuxInfo.PlaySessionId) {
          info = remuxInfo;
          source = remuxInfo.MediaSources[0];
          playSessionId = remuxInfo.PlaySessionId;
        }
      } catch {
        // Keep initial response if remux negotiation payload cannot be parsed.
      }
    }

    // Disc folders cannot be sent as a single file; require explicit user confirmation to transcode.
    if (!allowVideoTranscode && (source.VideoType === "Dvd" || source.VideoType === "BluRay")) {
      throw new ApiError(
        "Invalid",
        "This title is a DVD or Blu-ray folder, which Jellyfin cannot send as one file. It can convert it to a stream this device plays.",
        0,
        { conversionRequired: true },
      );
    }

    const transcodeReasons = source.TranscodeReasons ?? [];
    const classification = classifyDirectStreamReasons(transcodeReasons);

    let method: PlayMethod;
    let streamUrl: string;
    let reason: string | null = null;

    if (forcedTranscode) {
      if (!source.TranscodingUrl) {
        throw new ApiError("Server", "Jellyfin did not offer a converted stream for this title.");
      }
      method = "Transcode";
      streamUrl = withApiKey(`${base}${source.TranscodingUrl}`, session.accessToken);
      reason = classification.label;
    } else if (source.SupportsDirectPlay !== false && !source.TranscodingUrl) {
      method = "DirectPlay";
      streamUrl = jellyfinUrl(base, `/Videos/${encodedId}/stream`, {
        static: "true",
        mediaSourceId: source.Id ?? itemId,
        PlaySessionId: playSessionId,
        ApiKey: session.accessToken,
      });
    } else if (source.TranscodingUrl) {
      if (classification.videoTranscodeNeeded && !allowVideoTranscode) {
        throw new ApiError(
          "Invalid",
          `This TV cannot directly decode this video (${classification.label ?? "unsupported video codec"}). Jellyfin can convert it to a compatible stream.`,
          0,
          { conversionRequired: true, reasons: transcodeReasons },
        );
      }
      method = classification.videoTranscodeNeeded ? "Transcode" : "DirectStream";
      streamUrl = withApiKey(`${base}${source.TranscodingUrl}`, session.accessToken);
      reason = classification.label;
    } else {
      method = "DirectPlay";
      streamUrl = jellyfinUrl(base, `/Videos/${encodedId}/stream`, {
        static: "true",
        mediaSourceId: source.Id ?? itemId,
        PlaySessionId: playSessionId,
        ApiKey: session.accessToken,
      });
    }

    const sourceId = source.Id ?? itemId;
    const encodedSourceId = encodeUriComponentStrict(sourceId);
    const externalSubtitles: ExternalSubtitle[] = (source.MediaStreams ?? [])
      .filter((s) => {
        if (s.Type !== "Subtitle" || !s.Codec) return false;
        // Include both standalone external files and embedded tracks Jellyfin exposes via External delivery.
        const deliveryMethod = (s.DeliveryMethod ?? "").toLowerCase();
        return s.IsExternal === true || deliveryMethod === "external" || Boolean(s.DeliveryUrl);
      })
      .map((s): ExternalSubtitle | null => {
        const rawCodec = (s.Codec ?? "").toLowerCase();
        const ext = rawCodec === "subrip" ? "srt" : rawCodec;
        const idx = s.Index ?? 0;
        const deliveryUrl = s.DeliveryUrl?.trim();
        const deliveredCodec = deliveredSubtitleCodec(rawCodec, deliveryUrl);
        let uri: string | null;
        if (deliveryUrl) {
          uri = resolveSubtitleDeliveryUri(
            base,
            deliveryUrl,
            s.IsExternalUrl === true,
            session.accessToken,
          );
        } else {
          uri = jellyfinUrl(base, `/Videos/${encodedId}/${encodedSourceId}/Subtitles/${idx}/Stream.${ext}`, {
            ApiKey: session.accessToken,
          });
        }
        if (!uri) return null;
        return {
          index: idx,
          codec: deliveredCodec,
          uri,
          label: s.DisplayTitle ?? `Subtitle ${idx}`,
        };
      })
      .filter((s): s is ExternalSubtitle => s !== null);

    const epTag = episodeCode(item.ParentIndexNumber, item.IndexNumber);
    const subtitle =
      options.target.kind === "episode"
        ? [item.SeriesName, epTag].filter((v): v is string => Boolean(v && v.trim())).join(" · ") || null
        : null;

    return {
      session,
      itemId,
      mediaSourceId: sourceId,
      playSessionId,
      method,
      reason,
      source: streamUrl,
      externalSubtitles,
      title: item.Name ?? "",
      subtitle,
      artworkUrl: jellyfinUrl(base, `/Items/${encodedId}/Images/Primary`, { maxWidth: "600" }),
      durationSeconds: (item.RunTimeTicks ?? 0) / TICKS_PER_SECOND,
      resumeSeconds: (item.UserData?.PlaybackPositionTicks ?? 0) / TICKS_PER_SECOND,
    };
  },

  async reportPlayback(params: {
    playback: PlaybackPlan;
    event: PlaybackEvent;
    state: PlaybackReportState;
    fetchFn?: FetchLike;
    appVersion?: string;
    deviceName?: string;
    signal?: AbortSignal;
  }): Promise<void> {
    const body: Record<string, unknown> = {
      ItemId: params.playback.itemId,
      MediaSourceId: params.playback.mediaSourceId,
      PlaySessionId: params.playback.playSessionId,
      PositionTicks: Math.round(Math.max(0, params.state.positionSeconds) * TICKS_PER_SECOND),
      IsPaused: params.state.paused,
      CanSeek: true,
      PlayMethod: params.playback.method,
    };
    if (params.event === "Stopped") {
      body.Failed = params.state.failed === true;
    }
    await jellyfinRequest({
      session: params.playback.session,
      fetchFn: params.fetchFn ?? ((input, init) => globalThis.fetch(input, init)),
      appVersion: params.appVersion ?? __CONSTELLARR_APP_VERSION__,
      deviceName: params.deviceName ?? "Constellarr TV",
      method: "POST",
      path: PLAYBACK_EVENT_PATH[params.event],
      body,
      signal: params.signal,
    });
  },
};
