import { describe, expect, it, vi } from "vitest";
import { DiscoveryApi, type ExploreCard } from "./discovery";
import { formatFailureReason, releasePickerRequestFor } from "./downloads";
import { RequestsApi, type MediaRequest } from "./requests";
import { ArtworkBlobCache, resolveArtwork } from "./artwork";
import { ApiClient, type FetchLike } from "./client";
import { parseSseBuffer, type ServerEvent, streamEvents } from "./events";
import {
  avatarInitials,
  formatBytes,
  formatClock,
  formatDuration,
  formatEpisodeCode,
  statusForLibraryWord,
} from "./formatters";
import { TvApi } from "./tv";
import { ApiError, redactStreamUrls } from "./types";

function makeStreamResponse(chunks: string[], init: { status?: number; contentType?: string } = {}): Response {
  const encoder = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk));
      }
      controller.close();
    },
  });
  return new Response(stream, {
    status: init.status ?? 200,
    headers: {
      "Content-Type": init.contentType ?? "text/event-stream; charset=utf-8",
    },
  });
}

describe("ApiClient security and error handling", () => {
  it("always uses redirect: 'manual', sends Bearer token, and rejects opaqueredirect", async () => {
    const mockFetch = vi.fn<FetchLike>(async () => {
      return {
        type: "opaqueredirect",
        status: 0,
        headers: new Headers(),
        text: async () => "",
      } as unknown as Response;
    });

    const client = new ApiClient({
      serverUrl: "http://192.168.1.10:8080",
      token: "ctlr_secret",
      fetchFn: mockFetch,
    });

    await expect(client.get("/auth/me")).rejects.toMatchObject({
      kind: "Redirected",
    });
    expect(mockFetch).toHaveBeenCalledWith(
      "http://192.168.1.10:8080/api/v1/auth/me",
      expect.objectContaining({
        redirect: "manual",
        headers: expect.objectContaining({ Authorization: "Bearer ctlr_secret" }),
      }),
    );
  });

  it("extracts server error message and triggers onAuthFailure on 401/403", async () => {
    const onAuthFailure = vi.fn();
    const mockFetch = vi.fn<FetchLike>(async () => {
      return new Response(JSON.stringify({ error: "token revoked" }), {
        status: 401,
        headers: { "Content-Type": "application/json" },
      });
    });

    const client = new ApiClient({
      serverUrl: "http://nas:8080",
      token: "ctlr_old",
      fetchFn: mockFetch,
      onAuthFailure,
    });

    await expect(client.get("/movies")).rejects.toThrow("token revoked");
    expect(onAuthFailure).toHaveBeenCalledWith(401);
  });

  it("sends JSON Content-Type and '{}' body for empty POST writes", async () => {
    const mockFetch = vi.fn<FetchLike>(async () => {
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    });

    const client = new ApiClient({ serverUrl: "http://nas:8080", fetchFn: mockFetch });
    await client.post("/movies/m1/search");

    expect(mockFetch).toHaveBeenCalledWith(
      "http://nas:8080/api/v1/movies/m1/search",
      expect.objectContaining({
        method: "POST",
        body: "{}",
        headers: expect.objectContaining({
          "Content-Type": "application/json; charset=utf-8",
        }),
      }),
    );
  });

  it("sends selected seasons for requests and only manual search for direct selection", async () => {
    const fetchFn = vi.fn<FetchLike>(async () => new Response("{}"));
    const client = new ApiClient({ serverUrl: "https://tv.example.test", fetchFn });
    const show = { mediaType: "tv", tmdbId: 7 } as ExploreCard;
    await DiscoveryApi.acquire(client, show, false, [2, 1]);
    await DiscoveryApi.acquire(client, show, true, [2, 1]);
    expect(fetchFn.mock.calls.map(([, options]) => JSON.parse(String(options?.body)))).toEqual([
      { mediaType: "tv", tmdbId: 7, action: "request", seasons: [1, 2] },
      { mediaType: "tv", tmdbId: 7, action: "add", search: "manual" },
    ]);
  });

  it("rechecks the scope of an approval before sending a manual decision", async () => {
    const request = { id: "r", status: "pending", seasons: [1], delivery: {} } as MediaRequest;
    const fetchFn = vi.fn<FetchLike>(async () => new Response(JSON.stringify({ request })));
    const client = new ApiClient({ serverUrl: "https://tv.example.test", fetchFn });
    await expect(RequestsApi.approveRequest(client, { ...request, seasons: [1, 2] }, true))
      .rejects.toMatchObject({ status: 409 });
    expect(fetchFn).toHaveBeenCalledTimes(1);
    await RequestsApi.approveRequest(client, request, true);
    expect(fetchFn).toHaveBeenLastCalledWith("https://tv.example.test/api/v1/requests/r/approve",
      expect.objectContaining({ credentials: "omit", method: "POST", body: '{"search":"manual"}' }));
  });

  it("resumes a saved manual approval without asking to change library settings", async () => {
    const request = { id: "r", status: "approving", delivery: { approval: { manual: true, monitored: true } } } as MediaRequest;
    const fetchFn = vi.fn<FetchLike>(async () => new Response(JSON.stringify({ request })));
    const client = new ApiClient({ serverUrl: "https://tv.example.test", fetchFn });
    await RequestsApi.approveRequest(client, request, true);
    expect(fetchFn).toHaveBeenLastCalledWith("https://tv.example.test/api/v1/requests/r/approve",
      expect.objectContaining({ method: "POST", body: "{}" }));
  });

  it("retries a transient poster outage once and leaves missing artwork alone", async () => {
    const fetchFn = vi.fn<FetchLike>(async () => new Response(null, { status: 404 }))
      .mockResolvedValueOnce(new Response(null, { status: 502 }));
    const cache = new ArtworkBlobCache({ fetchFn });
    const image = resolveArtwork("https://tv.example.test", "demo", "/api/v1/movie-poster", 320)!;
    expect(await cache.resolveUrl(image)).toBeNull();
    expect(fetchFn).toHaveBeenCalledTimes(2);
    expect(await cache.resolveUrl(image)).toBeNull();
    expect(fetchFn).toHaveBeenCalledTimes(3);
  });

  it("normalizes /tv summary payloads with omitted episodes while retaining summary counts", async () => {
    const mockFetch = vi.fn<FetchLike>(async () =>
      new Response(
        JSON.stringify([
          {
            id: "s-summary",
            metadata: { title: "Dune Prophecy", year: 2024 },
            monitored: true,
            status: "missing",
            downloaded: 0,
            total: 6,
            wanted: 6,
            missing: 6,
          },
        ]),
        { status: 200 },
      ),
    );
    const client = new ApiClient({ serverUrl: "http://nas:8080", token: "tok", fetchFn: mockFetch });
    const list = await TvApi.listSeries(client);

    expect(list).toHaveLength(1);
    expect(list[0]?.episodes).toEqual([]);
    expect(list[0]?.tags).toEqual([]);
    expect(list[0]?.downloaded).toBe(0);
    expect(list[0]?.total).toBe(6);
    expect(list[0]?.wanted).toBe(6);
    expect(list[0]?.missing).toBe(6);
  });

  it("redacts stream URLs with embedded Jellyfin ApiKey tokens", () => {
    const redacted = redactStreamUrls(
      "Playback failed for http://192.168.1.10:8096/Videos/123/stream?static=true&ApiKey=secret_key_xyz",
    );
    expect(redacted).not.toContain("secret_key_xyz");
    expect(redacted).toContain("[redacted-url]");
  });
});

describe("SSE parser and fetch-stream client", () => {
  it("parses all Constellarr event topics and holds split CRLF across chunks", () => {
    const text =
      ": connected\n\n" +
      'event: movies\ndata: {"id":"m1"}\n\n' +
      "event: torrents\ndata: {}\n\n" +
      'event: progress\ndata: {"topic":"torrents","id":"t1","state":"downloading","percent":42.5,"bytesPerSecond":1048576,"remainingSeconds":90}\n\n' +
      "event: unknown_topic\ndata: {}\n\n" +
      "event: resync\ndata: {}\n\n" +
      "event: account\ndata:\n\n" +
      "event: signed-out\ndata: {}\n\n";

    const parsed = parseSseBuffer(text);
    expect(parsed.rest).toBe("");
    expect(parsed.events).toEqual([
      { type: "topicChanged", topic: "movies", id: "m1" },
      { type: "topicChanged", topic: "torrents", id: null },
      {
        type: "progress",
        transfer: {
          topic: "torrents",
          id: "t1",
          state: "downloading",
          percent: 42.5,
          bytesPerSecond: 1048576,
          remainingSeconds: 90,
        },
      },
      { type: "resync" },
      { type: "accountChanged" },
      { type: "signedOut" },
    ]);

    const first = parseSseBuffer("event: progress\r");
    expect(first.events).toEqual([]);
    const second = parseSseBuffer(
      `${first.rest}\ndata: {"topic":"downloads","id":"d1","state":"downloading","percent":5,"bytesPerSecond":10,"remainingSeconds":60}\r\n\r\n`,
    );
    expect(second.events).toHaveLength(1);
    expect(second.events[0]).toMatchObject({ type: "progress", transfer: { id: "d1", percent: 5 } });
  });

  it("streams events over ReadableStream and refuses non-event-stream or 401 responses", async () => {
    const mockFetch = vi.fn<FetchLike>(async () =>
      makeStreamResponse([": connected\n\n", 'event: movies\ndata: {"id":"m42"}\n\n']),
    );
    const client = new ApiClient({
      serverUrl: "http://192.168.1.10:8080",
      token: "ctlr_tok",
      fetchFn: mockFetch,
    });

    const opened = vi.fn();
    const received: ServerEvent[] = [];
    await streamEvents({
      client,
      onOpen: opened,
      onEvent: (ev) => {
        received.push(ev);
      },
    });

    expect(opened).toHaveBeenCalledTimes(1);
    expect(received).toEqual([{ type: "topicChanged", topic: "movies", id: "m42" }]);

    const htmlFetch = vi.fn<FetchLike>(async () =>
      makeStreamResponse(["<html>Sign in</html>"], { status: 200, contentType: "text/html" }),
    );
    const htmlClient = new ApiClient({ serverUrl: "http://nas:8080", fetchFn: htmlFetch });
    const neverOpened = vi.fn();
    await expect(
      streamEvents({ client: htmlClient, onOpen: neverOpened, onEvent: () => undefined }),
    ).rejects.toBeInstanceOf(ApiError);
    expect(neverOpened).not.toHaveBeenCalled();
  });
});

describe("Artwork resolution and formatters", () => {
  it("caps local /api/v1/ thumbnails at 384px, keeps TMDB proxy originals above 384px, and strips auth for external URLs", () => {
    expect(resolveArtwork("http://nas:8080/", "tok", "/api/v1/movies/1/poster", 800)).toEqual({
      uri: "http://nas:8080/api/v1/movies/1/poster?w=384",
      headers: { Authorization: "Bearer tok" },
    });
    expect(resolveArtwork("http://nas:8080", "tok", "/api/v1/tmdb-image/abc.jpg", 900)).toEqual({
      uri: "http://nas:8080/api/v1/tmdb-image/abc.jpg",
      headers: { Authorization: "Bearer tok" },
    });
    expect(resolveArtwork("http://nas:8080", "tok", "https://cdn.example/poster.jpg", 300)).toEqual({
      uri: "https://cdn.example/poster.jpg",
      headers: {},
    });
  });

  it("formats bytes, clocks, durations, episode codes, status vocabulary, and initials", () => {
    expect(formatBytes(1536)).toBe("1.5 KB");
    expect(formatClock(3665)).toBe("1:01:05");
    expect(formatDuration(5400)).toBe("1h 30m");
    expect(formatEpisodeCode(2, 5)).toBe("S02E05");
    expect(avatarInitials("Jane Doe")).toBe("JD");
    expect(statusForLibraryWord("downloading", { progress: 67.9 })).toEqual({
      label: "Downloading 67%",
      tone: "signal",
      live: true,
    });
    expect(statusForLibraryWord("import-failed", { error: "Disk full" })).toEqual({
      label: "Failed — Disk full",
      tone: "destructive",
    });
  });

  it("formats backend Usenet/reject failure reasons and derives release picker recovery targets", () => {
    expect(
      formatFailureReason("too many missing articles (42 damaged blocks exceed 10 available PAR2 repair blocks)"),
    ).toBe("Too many articles are missing for PAR2 repair to rebuild this release.");
    expect(
      formatFailureReason("too many missing articles: release is unavailable on the configured Usenet servers"),
    ).toBe("This release is missing or incomplete on the configured Usenet servers.");
    expect(formatFailureReason("release rejected by user")).toBe("Release rejected and blocklisted.");
    expect(formatFailureReason("3 missing segment(s) and no PAR2; retry the download")).toBe(
      "Some articles are missing and the release has no repair data.",
    );
    expect(formatFailureReason("unpack failed; retry the download")).toBe("Unpack failed");

    expect(
      releasePickerRequestFor({
        mediaType: "movie",
        libraryId: "m1",
        title: "Heat",
        episodes: [],
        import: "pending",
      }),
    ).toEqual({ libraryId: "m1", label: "Heat" });
    expect(
      releasePickerRequestFor({
        mediaType: "tv",
        libraryId: "s1",
        title: "Andor",
        episodes: [{ season: 1, episode: 3 }],
        import: "pending",
      }),
    ).toEqual({ libraryId: "s1", label: "Andor · S01E03", tvTarget: { season: 1, episode: 3 } });
    expect(
      releasePickerRequestFor({
        mediaType: "tv",
        libraryId: "s1",
        title: "Andor",
        episodes: [
          { season: 2, episode: 1 },
          { season: 2, episode: 2 },
        ],
        import: "pending",
      }),
    ).toEqual({ libraryId: "s1", label: "Andor · Season 2", tvTarget: { season: 2, episode: 0 } });
    expect(
      releasePickerRequestFor({
        mediaType: "tv",
        libraryId: "s1",
        title: "Andor",
        episodes: [
          { season: 1, episode: 1 },
          { season: 2, episode: 1 },
        ],
        import: "pending",
      }),
    ).toEqual({ libraryId: "s1", label: "Andor", tvTarget: { season: -1, episode: 0 } });
    expect(
      releasePickerRequestFor({
        mediaType: "music",
        libraryId: "a1",
        title: "Discovery",
        episodes: [],
        import: "pending",
      }),
    ).toBeNull();
  });
});
