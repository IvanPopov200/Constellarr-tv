import { afterEach, describe, expect, it, vi } from "vitest";
import type { FetchLike } from "../api/client";
import { createPlaybackEngine, shouldUseTizenAvplay } from "./createEngine";
import { Html5HlsEngine } from "./html5HlsEngine";
import { PlaybackReporter, type ReportEvent, type ReportState } from "./playbackReporter";
import {
  decodePgsOffThread,
  parseSrt,
  parseWebVtt,
  PgsDecoder,
  renderPgsCue,
  SubtitleController,
} from "./subtitles";
import {
  isTizenAvplayAvailable,
  TizenAvplayEngine,
  type TizenAvplayApi,
  type TizenAvplayListener,
  type TizenAvplayState,
} from "./tizenAvplayEngine";
import type { AudioTrackInfo, EngineCallbacks, SubtitleTrackInfo } from "./types";

// ---------------------------------------------------------------------------
// Helpers to assemble valid Blu-ray PGS binary packets
// ---------------------------------------------------------------------------

function makePgsSegment(ptsTicks: number, segType: number, payload: number[]): number[] {
  const len = payload.length;
  return [
    0x50,
    0x47, // "PG" magic
    (ptsTicks >>> 24) & 0xff,
    (ptsTicks >>> 16) & 0xff,
    (ptsTicks >>> 8) & 0xff,
    ptsTicks & 0xff,
    0,
    0,
    0,
    0, // DTS = 0
    segType & 0xff,
    (len >>> 8) & 0xff,
    len & 0xff,
    ...payload,
  ];
}

function u16(value: number): [number, number] {
  return [(value >>> 8) & 0xff, value & 0xff];
}

function u24(value: number): [number, number, number] {
  return [(value >>> 16) & 0xff, (value >>> 8) & 0xff, value & 0xff];
}

function buildSyntheticPgsStream(options: { videoWidth?: number; videoHeight?: number } = {}): Uint8Array {
  const videoWidth = options.videoWidth ?? 1920;
  const videoHeight = options.videoHeight ?? 1080;

  // PCS @ 1.0s (90_000 ticks), Epoch Start (0x80), paletteId=0, 1 object at (100, 900)
  const pcs1Payload = [
    ...u16(videoWidth),
    ...u16(videoHeight),
    0x10, // frame rate
    ...u16(1), // composition number
    0x80, // Epoch Start
    0x00, // palette update flag
    0x00, // palette id
    0x01, // 1 composition object
    ...u16(1), // objectId = 1
    0x00, // windowId = 0
    0x00, // not cropped
    ...u16(100), // x = 100
    ...u16(900), // y = 900
  ];

  // WDS defining window 0
  const wdsPayload = [
    0x01, // 1 window
    0x00, // windowId = 0
    ...u16(100),
    ...u16(900),
    ...u16(6),
    ...u16(2),
  ];

  // PDS paletteId=0, version=0
  // Entry 0: transparent
  // Entry 1: studio white (Y=235, Cr=128, Cb=128, A=255 -> RGBA 255,255,255,255)
  // Entry 2: saturated red (Y=81, Cr=240, Cb=90, A=200)
  const pdsPayload = [
    0x00,
    0x00,
    0,
    16,
    128,
    128,
    0,
    1,
    235,
    128,
    128,
    255,
    2,
    81,
    240,
    90,
    200,
  ];

  // 6x2 RLE bitmap exercising single pixel, 0x00 (color-0 run), 0x80 (short color run),
  // 0xC0 (extended color run), and 0x00 0x00 (end-of-line):
  // Row 0: [1, 0, 0, 2, 2, 2]
  // Row 1: [1, 1, 1, 1, 1, 1]
  const rleData = [
    0x01, // single pixel color 1
    0x00,
    0x02, // 2 pixels of color 0
    0x00,
    0x83,
    0x02, // 3 pixels of color 2
    0x00,
    0x00, // EOL
    0x00,
    0xc0,
    0x06,
    0x01, // 6 pixels of color 1 (14-bit length opcode)
    0x00,
    0x00, // EOL
  ];

  // Split ODS into first (0x80) and last (0x40) fragments to verify multi-segment reassembly.
  const splitAt = 6;
  const firstRle = rleData.slice(0, splitAt);
  const secondRle = rleData.slice(splitAt);
  const odsFirstPayload = [
    ...u16(1), // objectId = 1
    0x00, // version
    0x80, // First in sequence
    ...u24(rleData.length + 4),
    ...u16(6), // width
    ...u16(2), // height
    ...firstRle,
  ];
  const odsLastPayload = [
    ...u16(1), // objectId = 1
    0x00, // version
    0x40, // Last in sequence
    ...secondRle,
  ];

  // Clear-screen PCS @ 4.0s (360_000 ticks), 0 objects
  const pcsClearPayload = [
    ...u16(videoWidth),
    ...u16(videoHeight),
    0x10,
    ...u16(2),
    0x00, // Normal
    0x00,
    0x00,
    0x00, // 0 composition objects -> clear display
  ];

  return new Uint8Array([
    ...makePgsSegment(90_000, 0x16, pcs1Payload),
    ...makePgsSegment(90_000, 0x17, wdsPayload),
    ...makePgsSegment(90_000, 0x14, pdsPayload),
    ...makePgsSegment(90_000, 0x15, odsFirstPayload),
    ...makePgsSegment(90_000, 0x15, odsLastPayload),
    ...makePgsSegment(90_000, 0x80, []),
    ...makePgsSegment(360_000, 0x16, pcsClearPayload),
    ...makePgsSegment(360_000, 0x80, []),
  ]);
}

// ---------------------------------------------------------------------------
// PlaybackReporter tests
// ---------------------------------------------------------------------------

describe("PlaybackReporter", () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it("serializes reports strictly in order without overlapping sends", async () => {
    const events: Array<{ event: ReportEvent; state: ReportState }> = [];
    let inFlight = 0;
    let maxConcurrent = 0;
    let now = 1_000;

    const resolvers: Array<() => void> = [];
    const reporter = new PlaybackReporter({
      initialPositionSeconds: 0,
      nowMs: () => now,
      send: async (event, state) => {
        inFlight += 1;
        maxConcurrent = Math.max(maxConcurrent, inFlight);
        await new Promise<void>((resolve) => {
          resolvers.push(() => {
            events.push({ event, state });
            inFlight -= 1;
            resolve();
          });
        });
      },
    });

    reporter.start();
    now += 10_000;
    reporter.onTick(10);
    reporter.stop();

    await vi.waitFor(() => expect(resolvers.length).toBe(1));
    // Only the first report should be in flight right now.
    expect(maxConcurrent).toBe(1);

    resolvers.shift()?.();
    await vi.waitFor(() => expect(resolvers.length).toBe(1));

    resolvers.shift()?.();
    await vi.waitFor(() => expect(resolvers.length).toBe(1));

    resolvers.shift()?.();
    await reporter.whenIdle();

    expect(maxConcurrent).toBe(1);
    expect(events.map((e) => e.event)).toEqual(["Start", "Progress", "Stopped"]);
    expect(events[1]?.state.positionSeconds).toBe(10);
    expect(events[2]?.state.failed).toBe(false);
  });

  it("enforces the 30s end-of-film rule and rejects seek-then-end drops", () => {
    const reporter = new PlaybackReporter({
      initialPositionSeconds: 590,
      send: async () => undefined,
    });

    reporter.start();
    // Before any real clock tick, pendingSeek is "Load" so onEnded must reject.
    expect(reporter.onEnded(600)).toBe(false);

    // Unknown or invalid runtime is rejected.
    reporter.onTick(595);
    expect(reporter.onEnded(0)).toBe(false);
    expect(reporter.onEnded(Number.NaN)).toBe(false);

    // More than 30s from end -> dropped stream, rejected.
    reporter.onTick(500);
    expect(reporter.onEnded(600)).toBe(false);

    // Within 30s of end, but followed immediately by a user seek with no tick -> rejected!
    reporter.onTick(585);
    reporter.onSeeked();
    expect(reporter.onEnded(600)).toBe(false);

    // Once a real clock sample lands within 30s of runtime, onEnded succeeds and snaps to duration.
    reporter.onTick(580);
    expect(reporter.onEnded(600)).toBe(true);
    expect(reporter.positionSeconds()).toBe(600);

    reporter.stop();
  });

  it("flushes last real position as Progress on failure before marking Stopped failed", async () => {
    const sent: Array<{ event: ReportEvent; state: ReportState }> = [];
    let now = 5_000;

    const reporter = new PlaybackReporter({
      initialPositionSeconds: 0,
      nowMs: () => now,
      send: async (event, state) => {
        sent.push({ event, state });
      },
    });

    reporter.start();
    now += 2_000;
    reporter.onTick(42.5);
    reporter.onFailed();
    // Subsequent ticks after failure must be ignored.
    reporter.onTick(99.0);
    reporter.stop();

    await reporter.whenIdle();

    expect(sent).toEqual([
      { event: "Start", state: { positionSeconds: 0, paused: false, failed: false } },
      { event: "Progress", state: { positionSeconds: 42.5, paused: false, failed: false } },
      { event: "Stopped", state: { positionSeconds: 42.5, paused: false, failed: true } },
    ]);
  });

  it("debounces pause/seek flushes using reportGapMs", async () => {
    vi.useFakeTimers();
    const sent: Array<{ event: ReportEvent; state: ReportState }> = [];
    let now = 1_000;

    const reporter = new PlaybackReporter({
      initialPositionSeconds: 0,
      nowMs: () => now,
      reportGapMs: 1_000,
      send: async (event, state) => {
        sent.push({ event, state });
      },
    });

    reporter.start();
    await Promise.resolve();
    expect(sent.map((e) => e.event)).toEqual(["Start"]);

    now = 1_200;
    reporter.onTick(5);
    reporter.onPausedChanged(true);
    await Promise.resolve();
    // Still inside 1000ms gap, so Progress is deferred 800ms.
    expect(sent.length).toBe(1);

    now = 2_000;
    await vi.advanceTimersByTimeAsync(800);
    await reporter.whenIdle();

    expect(sent).toEqual([
      { event: "Start", state: { positionSeconds: 0, paused: false, failed: false } },
      { event: "Progress", state: { positionSeconds: 5, paused: true, failed: false } },
    ]);

    reporter.stop();
  });

  it("isolates a hung report via timeout so Stopped still drains", async () => {
    vi.useFakeTimers();
    const sent: ReportEvent[] = [];
    let abortedFirst = false;

    const reporter = new PlaybackReporter({
      initialPositionSeconds: 0,
      reportTimeoutMs: 500,
      send: async (event, _state, signal) => {
        if (event === "Start") {
          return new Promise<void>((_resolve, reject) => {
            signal.addEventListener("abort", () => {
              abortedFirst = true;
              reject(new Error("aborted"));
            });
          });
        }
        sent.push(event);
      },
    });

    reporter.start();
    reporter.stop();

    await vi.advanceTimersByTimeAsync(500);
    await reporter.whenIdle();

    expect(abortedFirst).toBe(true);
    expect(sent).toEqual(["Stopped"]);
  });
});

// ---------------------------------------------------------------------------
// Subtitle parser & PGS decoder tests
// ---------------------------------------------------------------------------

describe("Subtitle parsers (SRT, WebVTT, ASS) & PGS binary decoder", () => {
  it("parses SRT cues cleanly with multi-line text and markup stripping", () => {
    const srt = `\uFEFF1
00:00:01,500 --> 00:00:04,250
<i>Hello</i>, world!
Second <b>line</b>

2
00:01:02.100 --> 00:01:05.000
{\\an8}Top note
`;
    const cues = parseSrt(srt);
    expect(cues).toHaveLength(2);
    expect(cues[0]).toEqual({
      startSeconds: 1.5,
      endSeconds: 4.25,
      text: "Hello, world!\nSecond line",
      alignment: 2,
    });
    expect(cues[1]).toEqual({
      startSeconds: 62.1,
      endSeconds: 65,
      text: "Top note",
      alignment: 2,
    });
  });

  it("parses WebVTT cues while skipping header/NOTE/STYLE blocks and cue tags", () => {
    const vtt = `WEBVTT - Demo

NOTE
This comment block should be ignored.

STYLE
::cue { color: white; }

cue-1
00:02.500 --> 00:05.000 align:middle line:85%
<v Alice>Hello <00:03.000>&amp; welcome!</v>

01:00:10.000 --> 01:00:12.500
Line one
<c.yellow>Line two</c>
`;
    const cues = parseWebVtt(vtt);
    expect(cues).toHaveLength(2);
    expect(cues[0]?.startSeconds).toBe(2.5);
    expect(cues[0]?.endSeconds).toBe(5);
    expect(cues[0]?.text).toBe("Hello & welcome!");
    expect(cues[1]?.startSeconds).toBe(3610);
    expect(cues[1]?.endSeconds).toBe(3612.5);
    expect(cues[1]?.text).toBe("Line one\nLine two");
  });

  it("rejects unsupported binary/styled codecs (VobSub, ASS) instead of falling through to SRT", async () => {
    const fetchFn = vi.fn<FetchLike>(async () => new Response("binary", { status: 200 }));
    const controller = new SubtitleController({ fetchFn });

    await expect(
      controller.loadExternal({ uri: "http://jf/sub.idx", codec: "vobsub" }),
    ).rejects.toThrow("not supported");
    await expect(
      controller.loadExternal({ uri: "http://jf/sub.ass", codec: "ass" }),
    ).rejects.toThrow("not supported");
    expect(fetchFn).not.toHaveBeenCalled();
  });

  it("decodes PGS bitmaps asynchronously via decodePgsOffThread", async () => {
    const stream = buildSyntheticPgsStream();
    const cues = await decodePgsOffThread(stream);
    expect(cues).toHaveLength(1);
    expect(cues[0]?.startSeconds).toBe(1);
    expect(cues[0]?.endSeconds).toBe(4);
  });

  it("decodes a real synthetic Blu-ray PGS binary RLE bitmap stream (PCS/WDS/PDS/ODS/END)", () => {
    const decoder = new PgsDecoder();
    const stream = buildSyntheticPgsStream();
    const cues = decoder.decode(stream);

    expect(cues).toHaveLength(1);
    const cue = cues[0];
    expect(cue).toBeDefined();
    if (!cue) return;

    expect(cue.startSeconds).toBe(1);
    expect(cue.endSeconds).toBe(4);
    expect(cue.videoWidth).toBe(1920);
    expect(cue.videoHeight).toBe(1080);
    expect(cue.objects).toHaveLength(1);

    const obj = cue.objects[0];
    expect(obj).toBeDefined();
    if (!obj) return;

    expect(obj.x).toBe(100);
    expect(obj.y).toBe(900);
    expect(obj.width).toBe(6);
    expect(obj.height).toBe(2);
    expect(obj.rgba.length).toBe(6 * 2 * 4);

    // Pixel (0, 0): palette entry 1 (white, alpha 255)
    expect(Array.from(obj.rgba.slice(0, 4))).toEqual([255, 255, 255, 255]);
    // Pixel (1, 0) and (2, 0): palette entry 0 (transparent)
    expect(Array.from(obj.rgba.slice(4, 8))).toEqual([0, 0, 0, 0]);
    expect(Array.from(obj.rgba.slice(8, 12))).toEqual([0, 0, 0, 0]);
    // Pixels (3..5, 0): palette entry 2 (red, alpha 200)
    for (let px = 3; px < 6; px++) {
      const base = px * 4;
      expect(obj.rgba[base]).toBeGreaterThan(220); // R
      expect(obj.rgba[base + 1]).toBeLessThan(40); // G
      expect(obj.rgba[base + 2]).toBeLessThan(40); // B
      expect(obj.rgba[base + 3]).toBe(200); // A
    }
    // Row 1: all 6 pixels white from 0xC0 extended RLE opcode
    for (let px = 0; px < 6; px++) {
      const base = (6 + px) * 4;
      expect(Array.from(obj.rgba.slice(base, base + 4))).toEqual([255, 255, 255, 255]);
    }
  });

  it("caps renderPgsCue canvas dimensions to 1080p when rendering 4K PGS cues", () => {
    const decoder = new PgsDecoder();
    const cues = decoder.decode(buildSyntheticPgsStream({ videoWidth: 3840, videoHeight: 2160 }));
    const cue = cues[0] ?? null;
    expect(cue).not.toBeNull();

    const drawImage = vi.fn();
    const clearRect = vi.fn();
    const putImageData = vi.fn();
    const fakeCtx = {
      clearRect,
      drawImage,
      putImageData,
      createImageData: (w: number, h: number) => ({
        width: w,
        height: h,
        data: new Uint8ClampedArray(w * h * 4),
      }),
    };

    const canvas = document.createElement("canvas");
    const protoSpy = vi
      .spyOn(HTMLCanvasElement.prototype, "getContext")
      .mockReturnValue(fakeCtx as unknown as CanvasRenderingContext2D);

    try {
      renderPgsCue(canvas, cue);

      expect(canvas.width).toBe(1920);
      expect(canvas.height).toBe(1080);
      expect(clearRect).toHaveBeenCalledWith(0, 0, 1920, 1080);
      expect(drawImage).toHaveBeenCalledTimes(1);
      // 4K object at (100, 900) size 6x2 scales by 0.5 onto 1080p canvas -> (50, 450) size 3x1
      expect(drawImage).toHaveBeenCalledWith(expect.anything(), 50, 450, 3, 1);
    } finally {
      protoSpy.mockRestore();
    }
  });

  it("SubtitleController uses redirect:manual, blocks redirects, and redacts URLs in errors", async () => {
    const fetchMock = vi.fn<FetchLike>(async (_input, init) => {
      expect(init?.redirect).toBe("manual");
      return new Response("", { status: 302, headers: { Location: "https://evil.example" } });
    });

    const controller = new SubtitleController({ fetchFn: fetchMock });
    await expect(
      controller.loadExternal({
        uri: "http://192.168.1.5:8096/Subtitles/1/Stream.srt?ApiKey=super-secret-token",
        codec: "srt",
      }),
    ).rejects.toThrow(/redirected/i);

    const failingFetch = vi.fn<FetchLike>(async () => {
      throw new Error("Failed loading http://192.168.1.5:8096/Subtitles/1/Stream.srt?ApiKey=super-secret-token");
    });
    const controller2 = new SubtitleController({ fetchFn: failingFetch });
    let errMsg = "";
    try {
      await controller2.loadExternal({
        uri: "http://192.168.1.5:8096/Subtitles/1/Stream.srt?ApiKey=super-secret-token",
        codec: "srt",
      });
    } catch (err) {
      errMsg = err instanceof Error ? err.message : "";
    }
    expect(errMsg).not.toContain("super-secret-token");
    expect(errMsg).toContain("[redacted-url]");
  });
});

// ---------------------------------------------------------------------------
// TizenAvplayEngine state machine tests
// ---------------------------------------------------------------------------

describe("TizenAvplayEngine state machine", () => {
  interface MockAvplayHarness {
    api: TizenAvplayApi;
    getListener: () => TizenAvplayListener | null;
    triggerPrepared: () => void;
    triggerPrepareError: (err: unknown) => void;
    getState: () => TizenAvplayState;
    calls: string[];
  }

  function installMockAvplay(durationMs = 600_000): MockAvplayHarness {
    let state: TizenAvplayState = "NONE";
    let listener: TizenAvplayListener | null = null;
    let onPrepSuccess: (() => void) | null = null;
    let onPrepError: ((err: unknown) => void) | null = null;
    const calls: string[] = [];

    const api: TizenAvplayApi = {
      open: vi.fn((url: string) => {
        if (state !== "NONE") throw new Error(`Invalid state for open: ${state}`);
        calls.push(`open:${url}`);
        state = "IDLE";
      }),
      close: vi.fn(() => {
        if (state !== "IDLE") throw new Error(`Invalid state for close: ${state}`);
        calls.push("close");
        state = "NONE";
      }),
      setDisplayRect: vi.fn((x: number, y: number, w: number, h: number) => {
        if (state !== "IDLE") throw new Error(`Invalid state for setDisplayRect: ${state}`);
        calls.push(`setDisplayRect:${x},${y},${w},${h}`);
      }),
      setListener: vi.fn((next: TizenAvplayListener) => {
        if (state !== "IDLE") throw new Error(`Invalid state for setListener: ${state}`);
        listener = next;
        calls.push("setListener");
      }),
      prepareAsync: vi.fn((onOk: () => void, onErr?: (err: unknown) => void) => {
        if (state !== "IDLE") throw new Error(`Invalid state for prepareAsync: ${state}`);
        onPrepSuccess = onOk;
        onPrepError = onErr ?? null;
        calls.push("prepareAsync");
      }),
      play: vi.fn(() => {
        if (state !== "READY" && state !== "PAUSED") {
          throw new Error(`Invalid state for play: ${state}`);
        }
        calls.push("play");
        state = "PLAYING";
      }),
      pause: vi.fn(() => {
        if (state !== "PLAYING") throw new Error(`Invalid state for pause: ${state}`);
        calls.push("pause");
        state = "PAUSED";
      }),
      stop: vi.fn(() => {
        if (state !== "READY" && state !== "PLAYING" && state !== "PAUSED") {
          throw new Error(`Invalid state for stop: ${state}`);
        }
        calls.push("stop");
        state = "IDLE";
      }),
      seekTo: vi.fn((ms: number, onOk?: () => void) => {
        if (state !== "READY" && state !== "PLAYING" && state !== "PAUSED") {
          throw new Error(`Invalid state for seekTo: ${state}`);
        }
        calls.push(`seekTo:${ms}`);
        onOk?.();
      }),
      getState: vi.fn(() => state),
      getDuration: vi.fn(() => durationMs),
      getTotalTrackInfo: vi.fn(() => [
        { type: "VIDEO", index: 0, extra_info: '{"Width":1920,"Height":1080}' },
        { type: "AUDIO", index: 1, extra_info: '{"language":"eng","channels":"6"}' },
        { type: "AUDIO", index: 2, extra_info: '{"language":"jpn","channels":"2"}' },
        { type: "TEXT", index: 3, extra_info: '{"track_lang":"eng","subtitle_type":"srt"}' },
      ]),
      setSelectTrack: vi.fn((type: "AUDIO" | "TEXT" | "VIDEO", idx: number) => {
        if (state !== "PLAYING" && state !== "PAUSED") {
          throw new Error(`Invalid state for setSelectTrack: ${state}`);
        }
        calls.push(`setSelectTrack:${type}:${idx}`);
      }),
      setExternalSubtitlePath: vi.fn((path: string) => {
        if (state === "NONE") throw new Error("Invalid state for setExternalSubtitlePath");
        calls.push(`setExternalSubtitlePath:${path}`);
      }),
      setSilentSubtitle: vi.fn((silent: boolean) => {
        calls.push(`setSilentSubtitle:${silent}`);
      }),
    };

    (window as unknown as { webapis?: { avplay?: TizenAvplayApi } }).webapis = { avplay: api };

    return {
      api,
      getListener: () => listener,
      triggerPrepared: () => {
        state = "READY";
        onPrepSuccess?.();
      },
      triggerPrepareError: (err: unknown) => {
        onPrepError?.(err);
      },
      getState: () => state,
      calls,
    };
  }

  afterEach(() => {
    delete (window as unknown as { webapis?: unknown }).webapis;
  });

  function createCallbacks(): {
    callbacks: EngineCallbacks;
    ready: number[];
    times: Array<[number, number]>;
    paused: boolean[];
    buffering: boolean[];
    tracks: Array<{ audio: AudioTrackInfo[]; subtitles: SubtitleTrackInfo[] }>;
    ended: number;
    errors: string[];
  } {
    const state = {
      ready: [] as number[],
      times: [] as Array<[number, number]>,
      paused: [] as boolean[],
      buffering: [] as boolean[],
      tracks: [] as Array<{ audio: AudioTrackInfo[]; subtitles: SubtitleTrackInfo[] }>,
      ended: 0,
      errors: [] as string[],
    };
    const callbacks: EngineCallbacks = {
      onReady: (dur) => state.ready.push(dur),
      onTimeUpdate: (pos, dur) => state.times.push([pos, dur]),
      onPausedChange: (p) => state.paused.push(p),
      onBufferingChange: (b) => state.buffering.push(b),
      onTracksChange: (audio, subtitles) => state.tracks.push({ audio, subtitles }),
      onEnded: () => {
        state.ended += 1;
      },
      onError: (msg) => state.errors.push(msg),
    };
    return { callbacks, ...state };
  }

  it("enforces NONE -> IDLE -> READY -> PLAYING -> PAUSED -> NONE transitions and selects tracks", async () => {
    const harness = installMockAvplay(600_000);
    expect(isTizenAvplayAvailable()).toBe(true);
    expect(shouldUseTizenAvplay("tizen")).toBe(true);
    expect(shouldUseTizenAvplay("webos")).toBe(false);

    const vttFetch = vi.fn<FetchLike>(async () => {
      return new Response("WEBVTT\n\n00:00:30.000 --> 00:00:35.000\nVTT overlay line\n", {
        status: 200,
      });
    });

    const cb = createCallbacks();
    const engine = createPlaybackEngine({
      platform: "tizen",
      videoElement: null,
      callbacks: cb.callbacks,
      fetchFn: vttFetch,
    });
    expect(engine).toBeInstanceOf(TizenAvplayEngine);

    const tizenEngine = engine as TizenAvplayEngine;
    expect(tizenEngine.getState()).toBe("NONE");

    engine.load("http://192.168.1.5:8096/Videos/v1/stream?static=true&ApiKey=secret123", {
      startPositionSeconds: 30,
      isHls: false,
      externalSubtitles: [
        {
          index: 10,
          codec: "srt",
          label: "English SRT",
          uri: "http://192.168.1.5:8096/Subtitles/10/Stream.srt?ApiKey=secret123",
        },
        {
          index: 11,
          codec: "vtt",
          label: "English VTT",
          uri: "http://192.168.1.5:8096/Subtitles/11/Stream.vtt?ApiKey=secret123",
        },
      ],
    });

    expect(tizenEngine.getState()).toBe("IDLE");
    expect(harness.calls).toContain("setDisplayRect:0,0,1920,1080");

    // Illegal operations in IDLE must be safely ignored by state guards.
    engine.play();
    engine.pause();
    expect(tizenEngine.getState()).toBe("IDLE");

    // Prepare completes -> READY -> seekTo(30000ms) -> PLAYING
    harness.triggerPrepared();
    expect(tizenEngine.getState()).toBe("PLAYING");
    expect(cb.ready).toEqual([600]);
    expect(harness.calls).toContain("seekTo:30000");

    const latestTracks = cb.tracks[cb.tracks.length - 1];
    expect(latestTracks?.audio).toHaveLength(2);
    expect(latestTracks?.subtitles).toHaveLength(3); // 2 external + 1 native embedded

    // Playtime callback converts ms -> seconds.
    harness.getListener()?.oncurrentplaytime?.(32_000);
    expect(cb.times[cb.times.length - 1]).toEqual([32, 600]);

    // Pause / resume transitions
    engine.pause();
    expect(tizenEngine.getState()).toBe("PAUSED");
    engine.togglePlayPause();
    expect(tizenEngine.getState()).toBe("PLAYING");

    // Select embedded Japanese audio track
    engine.selectAudioTrack("tizen-audio:2");
    expect(harness.calls).toContain("setSelectTrack:AUDIO:2");

    // Select external SRT -> uses native setExternalSubtitlePath + onsubtitlechange
    engine.selectSubtitleTrack("ext:10");
    expect(harness.calls).toContain(
      "setExternalSubtitlePath:http://192.168.1.5:8096/Subtitles/10/Stream.srt?ApiKey=secret123",
    );
    harness.getListener()?.onsubtitlechange?.(4_000, "<i>Native SRT line</i>");
    expect(engine.getActiveSubtitleText(33)).toBe("Native SRT line");

    // Select external VTT -> silences native subtitle and uses client-side SubtitleController
    engine.selectSubtitleTrack("ext:11");
    await vi.waitFor(() => {
      expect(vttFetch).toHaveBeenCalledTimes(1);
      expect(engine.getActiveSubtitleText(32)).toBe("VTT overlay line");
    });

    // Redacts URLs containing ApiKey from AVPlay errors
    harness
      .getListener()
      ?.onerror?.("PLAYER_ERROR_CONNECTION_FAILED http://192.168.1.5:8096/stream?ApiKey=secret123");
    expect(cb.errors[0]).not.toContain("secret123");
    expect(cb.errors[0]).toContain("[redacted-url]");

    // Clean teardown: PLAYING -> stop() -> IDLE -> close() -> NONE
    engine.destroy();
    expect(tizenEngine.getState()).toBe("NONE");
    expect(harness.getState()).toBe("NONE");
    expect(harness.calls.slice(-2)).toEqual(["stop", "close"]);
  });
});

// ---------------------------------------------------------------------------
// Html5HlsEngine tests
// ---------------------------------------------------------------------------

describe("Html5HlsEngine", () => {
  it("loads direct stream, applies startPosition once, switches native audio & external SRT, and redacts errors", async () => {
    const video = document.createElement("video");
    let currentTimeVal = 0;
    let durationVal = 300;
    let pausedVal = true;

    const nativeAudioTracks = [
      { id: "a0", label: "English 5.1", language: "eng", enabled: true },
      { id: "a1", label: "Japanese 2.0", language: "jpn", enabled: false },
    ];
    Object.defineProperty(video, "audioTracks", {
      configurable: true,
      value: nativeAudioTracks,
    });
    Object.defineProperty(video, "duration", {
      configurable: true,
      get: () => durationVal,
    });
    Object.defineProperty(video, "currentTime", {
      configurable: true,
      get: () => currentTimeVal,
      set: (v: number) => {
        currentTimeVal = v;
      },
    });
    Object.defineProperty(video, "paused", {
      configurable: true,
      get: () => pausedVal,
    });
    vi.spyOn(video, "load").mockImplementation(() => undefined);
    vi.spyOn(video, "play").mockImplementation(async () => {
      pausedVal = false;
      video.dispatchEvent(new Event("playing"));
    });
    vi.spyOn(video, "pause").mockImplementation(() => {
      pausedVal = true;
      video.dispatchEvent(new Event("pause"));
    });

    const srtFetch = vi.fn<FetchLike>(async () => {
      return new Response("1\n00:01:00,000 --> 00:01:10,000\nDirect play subtitle\n", { status: 200 });
    });

    const ready: number[] = [];
    const errors: string[] = [];
    let latestAudio: AudioTrackInfo[] = [];
    let latestSubs: SubtitleTrackInfo[] = [];

    const engine = new Html5HlsEngine(
      video,
      {
        onReady: (dur) => ready.push(dur),
        onTimeUpdate: () => undefined,
        onPausedChange: () => undefined,
        onBufferingChange: () => undefined,
        onTracksChange: (a, s) => {
          latestAudio = a;
          latestSubs = s;
        },
        onEnded: () => undefined,
        onError: (msg) => errors.push(msg),
      },
      { fetchFn: srtFetch },
    );

    engine.load("http://192.168.1.5:8096/Videos/v1/stream?static=true&ApiKey=topsecret", {
      startPositionSeconds: 65,
      isHls: false,
      externalSubtitles: [
        {
          index: 4,
          codec: "srt",
          label: "English",
          uri: "http://192.168.1.5:8096/Subtitles/4/Stream.srt?ApiKey=topsecret",
        },
      ],
    });

    video.dispatchEvent(new Event("loadedmetadata"));
    expect(ready).toEqual([300]);
    expect(currentTimeVal).toBe(65);
    expect(latestAudio).toHaveLength(2);
    expect(latestSubs).toHaveLength(1);

    // Firing loadedmetadata a second time must not re-apply startPosition.
    currentTimeVal = 90;
    durationVal = 300;
    video.dispatchEvent(new Event("loadedmetadata"));
    expect(currentTimeVal).toBe(90);

    // Switch native audio track
    engine.selectAudioTrack("native:a1");
    expect(nativeAudioTracks[0]?.enabled).toBe(false);
    expect(nativeAudioTracks[1]?.enabled).toBe(true);

    // Load external SRT subtitle
    engine.selectSubtitleTrack("ext:4");
    await vi.waitFor(() => {
      expect(engine.getActiveSubtitleText(65)).toBe("Direct play subtitle");
    });

    // Redact ApiKey URLs in HTML5 MediaError messages
    Object.defineProperty(video, "error", {
      configurable: true,
      value: {
        code: 2,
        message: "Failed http://192.168.1.5:8096/Videos/v1/stream?static=true&ApiKey=topsecret",
      },
    });
    video.dispatchEvent(new Event("error"));
    expect(errors[0]).not.toContain("topsecret");
    expect(errors[0]).toContain("[redacted-url]");

    engine.destroy();
  });
});
