import { describe, expect, it, vi } from "vitest";
import { ApiClient, type FetchLike } from "./client";
import {
  buildSmartTvDeviceProfile,
  detectSmartTvCapabilities,
  isConversionRequired,
  PlaybackApi,
  withApiKey,
} from "./playback";

function createPlaybackFetchMock(playbackInfoPayload: Record<string, unknown>): FetchLike {
  return vi.fn<FetchLike>(async (input) => {
    const url = String(input);
    if (url.endsWith("/api/v1/playback/session")) {
      return new Response(
        JSON.stringify({
          serverURL: "http://192.168.1.20:8096",
          userId: "jf-user-1",
          accessToken: "jf-token-secret",
        }),
        { status: 200 },
      );
    }
    if (url.endsWith("/api/v1/movies/m1/playback")) {
      return new Response(JSON.stringify({ itemId: "jf-item-9" }), { status: 200 });
    }
    if (url.includes("/Items/jf-item-9?")) {
      return new Response(
        JSON.stringify({
          Name: "Big Buck Bunny",
          RunTimeTicks: 6_000_000_000,
          UserData: { PlaybackPositionTicks: 1_200_000_000 },
        }),
        { status: 200 },
      );
    }
    if (url.includes("/Items/jf-item-9/PlaybackInfo")) {
      return new Response(JSON.stringify(playbackInfoPayload), { status: 200 });
    }
    return new Response("Not Found", { status: 404 });
  });
}

describe("4-tier Smart TV PlaybackApi & DeviceProfile", () => {
  it("builds platform DeviceProfiles: blocks Hi10P, keeps ContainerProfiles clean for remux, excludes Samsung DOVI Profile 5, and advertises PGS without fake ASS", () => {
    const webosCaps = detectSmartTvCapabilities("webos", {
      supportsHevc: true,
      supportsAv1: true,
      supportsDts: false,
      allowClientPgsSubtitles: true,
    });
    const webosProfile = buildSmartTvDeviceProfile(webosCaps, { allowVideoTranscode: false });

    const webosCodecs = webosProfile.CodecProfiles as Array<{
      Codec: string;
      Conditions: Array<{ Property: string; Value: string }>;
    }>;
    expect(webosCodecs.some((c) => c.Codec === "h264" && c.Conditions[0]?.Value === "8")).toBe(true);
    expect(webosCodecs.some((c) => c.Codec === "hevc")).toBe(false);

    // ContainerProfiles must NOT carry VideoRangeType (which forces full video transcode in Jellyfin).
    expect(webosProfile.ContainerProfiles).toEqual([]);

    const remuxProfile = buildSmartTvDeviceProfile(webosCaps, {
      allowVideoTranscode: false,
      excludeMkvDirectPlay: true,
    });
    const directProfiles = remuxProfile.DirectPlayProfiles as Array<{ Container: string }>;
    expect(directProfiles[0]?.Container).not.toContain("mkv");

    const subs = webosProfile.SubtitleProfiles as Array<{ Format: string; Method: string }>;
    expect(subs.some((s) => s.Format === "pgs" && s.Method === "External")).toBe(true);
    expect(subs.some((s) => s.Format === "ass")).toBe(false);

    // Samsung Tizen lacks Dolby Vision: must exclude Profile 5 (DOVI) on HEVC so conversion prompt triggers.
    const tizenCaps = detectSmartTvCapabilities("tizen", { supportsHevc: true });
    const tizenProfile = buildSmartTvDeviceProfile(tizenCaps, { allowVideoTranscode: false });
    const tizenCodecs = tizenProfile.CodecProfiles as Array<{
      Codec: string;
      Conditions: Array<{ Property: string; Value: string }>;
    }>;
    expect(
      tizenCodecs.some(
        (c) =>
          c.Codec === "hevc" &&
          c.Conditions.some((cond) => cond.Property === "VideoRangeType" && cond.Value === "DOVI"),
      ),
    ).toBe(true);
  });

  it("renegotiates LG webOS Dolby Vision MKV without MKV direct play to yield lossless ContainerNotSupported DirectStream", async () => {
    const playbackBodies: Array<Record<string, unknown>> = [];
    const fetchFn = vi.fn<FetchLike>(async (input, init) => {
      const url = String(input);
      if (url.endsWith("/api/v1/playback/session")) {
        return new Response(
          JSON.stringify({
            serverURL: "http://192.168.1.20:8096",
            userId: "jf-user-1",
            accessToken: "jf-token-secret",
          }),
          { status: 200 },
        );
      }
      if (url.endsWith("/api/v1/movies/m1/playback")) {
        return new Response(JSON.stringify({ itemId: "jf-item-9" }), { status: 200 });
      }
      if (url.includes("/Items/jf-item-9?")) {
        return new Response(JSON.stringify({ Name: "DV Demo", RunTimeTicks: 6_000_000_000 }), { status: 200 });
      }
      if (url.includes("/Items/jf-item-9/PlaybackInfo")) {
        const body = JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>;
        playbackBodies.push(body);
        const dp = (body.DeviceProfile as { DirectPlayProfiles: Array<{ Container: string }> }).DirectPlayProfiles[0];
        if (dp?.Container.includes("mkv")) {
          return new Response(
            JSON.stringify({
              PlaySessionId: "ps-dp",
              MediaSources: [
                {
                  Id: "ms-dv",
                  Container: "mkv",
                  SupportsDirectPlay: true,
                  MediaStreams: [{ Type: "Video", Codec: "hevc", VideoRangeType: "DOVIWithHDR10" }],
                },
              ],
            }),
            { status: 200 },
          );
        }
        return new Response(
          JSON.stringify({
            PlaySessionId: "ps-remux",
            MediaSources: [
              {
                Id: "ms-dv",
                Container: "mkv",
                SupportsDirectPlay: false,
                SupportsDirectStream: true,
                TranscodingUrl: "/videos/jf-item-9/master.m3u8?PlaySessionId=ps-remux",
                TranscodeReasons: ["ContainerNotSupported"],
                MediaStreams: [{ Type: "Video", Codec: "hevc", VideoRangeType: "DOVIWithHDR10" }],
              },
            ],
          }),
          { status: 200 },
        );
      }
      return new Response("Not Found", { status: 404 });
    });

    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });
    const plan = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("webos"),
      allowVideoTranscode: false,
    });

    expect(playbackBodies).toHaveLength(2);
    expect(plan.method).toBe("DirectStream");
    expect(plan.reason).toBe("ContainerNotSupported");
    expect(plan.source).toContain("/videos/jf-item-9/master.m3u8");
  });

  it("derives delivered subtitle codec from DeliveryUrl and never leaks Jellyfin tokens to third-party IsExternalUrl hosts", async () => {
    const fetchFn = createPlaybackFetchMock({
      PlaySessionId: "ps-sub",
      MediaSources: [
        {
          Id: "ms-1",
          SupportsDirectPlay: true,
          MediaStreams: [
            {
              Type: "Subtitle",
              Index: 3,
              IsExternal: false,
              DeliveryMethod: "External",
              DeliveryUrl: "/Videos/jf-item-9/ms-1/Subtitles/3/0/Stream.vtt?api_key=jf-token-secret",
              Codec: "ass",
              DisplayTitle: "English (Converted VTT)",
            },
            {
              Type: "Subtitle",
              Index: 4,
              IsExternal: true,
              IsExternalUrl: true,
              DeliveryMethod: "External",
              DeliveryUrl: "https://subtitles.thirdparty.example/track-4.vtt",
              Codec: "vtt",
              DisplayTitle: "Remote VTT",
            },
            {
              Type: "Subtitle",
              Index: 5,
              IsExternal: true,
              IsExternalUrl: false,
              DeliveryMethod: "External",
              DeliveryUrl: "https://other-host.example/track-5.srt",
              Codec: "srt",
              DisplayTitle: "Cross-origin SRT",
            },
          ],
        },
      ],
    });
    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });
    const plan = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("webos"),
    });

    expect(plan.externalSubtitles).toHaveLength(3);
    // Delivered format is derived from Stream.vtt even though source codec was ass.
    expect(plan.externalSubtitles[0]).toMatchObject({
      index: 3,
      codec: "vtt",
      label: "English (Converted VTT)",
    });
    expect(plan.externalSubtitles[0]?.uri).toContain("/Subtitles/3/0/Stream.vtt?ApiKey=jf-token-secret");

    // Third-party IsExternalUrl and cross-origin hosts must NEVER receive Jellyfin accessToken.
    expect(plan.externalSubtitles[1]?.uri).toBe("https://subtitles.thirdparty.example/track-4.vtt");
    expect(plan.externalSubtitles[1]?.uri).not.toContain("jf-token-secret");
    expect(plan.externalSubtitles[2]?.uri).toBe("https://other-host.example/track-5.srt");
    expect(plan.externalSubtitles[2]?.uri).not.toContain("jf-token-secret");
  });

  it("gates ContainerBitrateExceedsLimit behind explicit video conversion confirmation", async () => {
    const fetchFn = createPlaybackFetchMock({
      PlaySessionId: "ps-br",
      MediaSources: [
        {
          Id: "ms-1",
          SupportsDirectPlay: false,
          TranscodingUrl: "/videos/jf-item-9/master.m3u8?PlaySessionId=ps-br",
          TranscodeReasons: ["ContainerBitrateExceedsLimit"],
          MediaStreams: [],
        },
      ],
    });
    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });

    let caught: unknown = null;
    try {
      await PlaybackApi.loadPlayback({
        client,
        target: { kind: "movie", id: "m1" },
        mayReach: async () => true,
        capabilities: detectSmartTvCapabilities("webos"),
        allowVideoTranscode: false,
      });
    } catch (err) {
      caught = err;
    }
    expect(isConversionRequired(caught)).toBe(true);

    const confirmed = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("webos"),
      allowVideoTranscode: true,
    });
    expect(confirmed.method).toBe("Transcode");
  });

  it("uses Tier 1 DirectPlay when Jellyfin reports direct play support", async () => {
    const fetchFn = createPlaybackFetchMock({
      PlaySessionId: "ps-1",
      MediaSources: [{ Id: "ms-1", SupportsDirectPlay: true, MediaStreams: [] }],
    });
    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });

    const plan = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("webos"),
    });

    expect(plan.method).toBe("DirectPlay");
    expect(plan.source).toContain("/Videos/jf-item-9/stream?");
    expect(plan.source).toContain("static=true");
    expect(plan.durationSeconds).toBe(600);
    expect(plan.resumeSeconds).toBe(120);
  });

  it("uses Tier 3 DirectStream automatically for audio-only conversion (e.g. TrueHD/DTS) without video transcode prompt", async () => {
    const fetchFn = createPlaybackFetchMock({
      PlaySessionId: "ps-2",
      MediaSources: [
        {
          Id: "ms-1",
          SupportsDirectPlay: false,
          SupportsDirectStream: true,
          TranscodingUrl: "/videos/jf-item-9/master.m3u8?api_key=jf-token-secret",
          TranscodeReasons: ["AudioCodecNotSupported"],
          MediaStreams: [],
        },
      ],
    });
    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });

    const plan = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("tizen"),
    });

    expect(plan.method).toBe("DirectStream");
    expect(plan.reason).toBe("AudioCodecNotSupported");
    expect(plan.source).toContain("ApiKey=jf-token-secret");
    expect(plan.source).not.toContain("api_key=");
  });

  it("requires explicit confirmation before Tier 4 video transcode (e.g. Hi10P 10-bit H.264)", async () => {
    const fetchFn = createPlaybackFetchMock({
      PlaySessionId: "ps-3",
      MediaSources: [
        {
          Id: "ms-1",
          SupportsDirectPlay: false,
          TranscodingUrl: "/videos/jf-item-9/master.m3u8?PlaySessionId=ps-3",
          TranscodeReasons: ["VideoBitDepthNotSupported"],
          MediaStreams: [],
        },
      ],
    });
    const client = new ApiClient({ serverUrl: "http://192.168.1.10:8080", token: "t", fetchFn });

    let caught: unknown = null;
    try {
      await PlaybackApi.loadPlayback({
        client,
        target: { kind: "movie", id: "m1" },
        mayReach: async () => true,
        capabilities: detectSmartTvCapabilities("webos"),
        allowVideoTranscode: false,
      });
    } catch (err) {
      caught = err;
    }
    expect(isConversionRequired(caught)).toBe(true);

    const confirmed = await PlaybackApi.loadPlayback({
      client,
      target: { kind: "movie", id: "m1" },
      mayReach: async () => true,
      capabilities: detectSmartTvCapabilities("webos"),
      allowVideoTranscode: true,
    });
    expect(confirmed.method).toBe("Transcode");
  });

  it("rewrites legacy api_key parameters to ApiKey", () => {
    expect(withApiKey("http://jf/master.m3u8?api_key=abc", "abc")).toBe(
      "http://jf/master.m3u8?ApiKey=abc",
    );
    expect(withApiKey("http://jf/master.m3u8?x=1", "abc")).toBe(
      "http://jf/master.m3u8?x=1&ApiKey=abc",
    );
  });
});
