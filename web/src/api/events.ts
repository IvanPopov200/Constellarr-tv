// Ported from app/src/main/java/app/constellarr/tv/core/api/EventsApi.kt.
// Uses fetch() streaming (ReadableStream + TextDecoder) because browser EventSource
// cannot attach Authorization: Bearer headers.

import { type ApiClient, detectRedirect } from "./client";
import { ApiError, isAbortError } from "./types";

export interface TransferProgress {
  topic: string;
  id: string;
  state: string;
  percent: number;
  bytesPerSecond: number;
  remainingSeconds: number;
}

export type ServerEvent =
  | { type: "topicChanged"; topic: string; id: string | null }
  | { type: "progress"; transfer: TransferProgress }
  | { type: "resync" }
  | { type: "accountChanged" }
  | { type: "signedOut" };

export interface ParsedSseChunk {
  events: ServerEvent[];
  rest: string;
}

const CHANGE_TOPICS = new Set([
  "downloads",
  "torrents",
  "movies",
  "tv",
  "music",
  "subtitles",
  "requests",
  "recommendations",
  "alerts",
]);

const ALL_TOPICS = new Set([
  ...CHANGE_TOPICS,
  "progress",
  "resync",
  "account",
  "signed-out",
]);

export function parseSseBuffer(text: string): ParsedSseChunk {
  // A chunk may split between \r and \n of one line break, so hold a trailing \r for the next chunk.
  const held = text.endsWith("\r") ? "\r" : "";
  const body = text
    .slice(0, text.length - held.length)
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n");
  const blocks = body.split("\n\n");
  const rest = (blocks[blocks.length - 1] ?? "") + held;
  const completeCount = blocks.length - 1;
  if (completeCount <= 0) {
    return { events: [], rest };
  }

  const events: ServerEvent[] = [];
  for (let idx = 0; idx < completeCount; idx++) {
    const block = blocks[idx] ?? "";
    let topic = "message";
    const dataParts: string[] = [];
    for (const line of block.split("\n")) {
      if (line.startsWith("event:")) {
        topic = line.slice(6).trim();
      } else if (line.startsWith("data:")) {
        dataParts.push(line.slice(5).trim());
      }
    }
    if (!ALL_TOPICS.has(topic)) continue;
    const rawData = dataParts.join("");

    let parsedObj: Record<string, unknown>;
    try {
      if (rawData.length === 0) {
        parsedObj = {};
      } else {
        const parsed: unknown = JSON.parse(rawData);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) continue;
        parsedObj = parsed as Record<string, unknown>;
      }
    } catch {
      continue;
    }

    if (topic === "progress") {
      const transfer: TransferProgress = {
        topic: typeof parsedObj.topic === "string" ? parsedObj.topic : "",
        id: typeof parsedObj.id === "string" ? parsedObj.id : "",
        state: typeof parsedObj.state === "string" ? parsedObj.state : "",
        percent: typeof parsedObj.percent === "number" ? parsedObj.percent : 0,
        bytesPerSecond: typeof parsedObj.bytesPerSecond === "number" ? parsedObj.bytesPerSecond : 0,
        remainingSeconds:
          typeof parsedObj.remainingSeconds === "number" ? parsedObj.remainingSeconds : 0,
      };
      events.push({ type: "progress", transfer });
    } else if (topic === "resync") {
      events.push({ type: "resync" });
    } else if (topic === "account") {
      events.push({ type: "accountChanged" });
    } else if (topic === "signed-out") {
      events.push({ type: "signedOut" });
    } else {
      const idVal = typeof parsedObj.id === "string" && parsedObj.id.length > 0 ? parsedObj.id : null;
      events.push({ type: "topicChanged", topic, id: idVal });
    }
  }
  return { events, rest };
}

export interface StreamEventsOptions {
  client: ApiClient;
  onOpen: () => void;
  onEvent: (event: ServerEvent) => void | Promise<void>;
  idleTimeoutMs?: number;
  signal?: AbortSignal;
}

export async function streamEvents(options: StreamEventsOptions): Promise<void> {
  const idleTimeoutMs = options.idleTimeoutMs ?? 50_000;
  const endpoint = options.client.authorized("/events");
  const controller = new AbortController();
  let timedOut = false;

  const onExternalAbort = () => controller.abort();
  if (options.signal) {
    if (options.signal.aborted) {
      return;
    }
    options.signal.addEventListener("abort", onExternalAbort, { once: true });
  }

  let idleTimer: ReturnType<typeof globalThis.setTimeout> | null = null;
  const resetIdleTimer = () => {
    if (idleTimer !== null) globalThis.clearTimeout(idleTimer);
    idleTimer = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, idleTimeoutMs);
  };
  const clearIdleTimer = () => {
    if (idleTimer !== null) {
      globalThis.clearTimeout(idleTimer);
      idleTimer = null;
    }
  };

  resetIdleTimer();

  try {
    let response: Response;
    try {
      response = await options.client.fetchFn(endpoint.uri, {
        method: "GET",
        headers: {
          ...endpoint.headers,
          Accept: "text/event-stream",
        },
        credentials: "omit",
        redirect: "manual",
        signal: controller.signal,
      });
    } catch (err) {
      if (isAbortError(err) && !timedOut && options.signal?.aborted) {
        return;
      }
      throw new ApiError("Network", "The server could not be reached.");
    }

    const redirectErr = detectRedirect(
      endpoint.uri,
      response.status,
      response.headers.get("Location"),
      response.type,
    );
    if (redirectErr) {
      throw redirectErr;
    }

    if (response.status < 200 || response.status > 299) {
      const kind = response.status === 401 ? "Unauthorized" : "Server";
      throw new ApiError(kind, `The event stream answered ${response.status}.`, response.status);
    }

    const contentType = response.headers.get("Content-Type") ?? "";
    if (!contentType.toLowerCase().startsWith("text/event-stream")) {
      throw new ApiError(
        "Server",
        "The event stream answered with something other than events.",
        response.status,
      );
    }

    const reader = response.body?.getReader();
    if (!reader) {
      throw new ApiError("Server", "The event stream did not return a readable body.", response.status);
    }

    const decoder = new TextDecoder("utf-8", { fatal: false });
    let opened = false;
    let rest = "";

    try {
      while (!controller.signal.aborted) {
        resetIdleTimer();
        const { done, value } = await reader.read();
        if (done) break;
        if (!value || value.byteLength === 0) continue;

        if (!opened) {
          opened = true;
          options.onOpen();
        }

        const chunkText = decoder.decode(value, { stream: true });
        const parsed = parseSseBuffer(rest + chunkText);
        rest = parsed.rest;
        for (const event of parsed.events) {
          if (controller.signal.aborted) return;
          await options.onEvent(event);
        }
      }
    } catch (err) {
      if (isAbortError(err) && !timedOut && options.signal?.aborted) {
        return;
      }
      throw new ApiError("Network", "The event stream was interrupted.");
    } finally {
      try {
        await reader.cancel();
      } catch {
        // Ignore cleanup errors on already-closed streams.
      }
    }
  } finally {
    clearIdleTimer();
    if (options.signal) {
      options.signal.removeEventListener("abort", onExternalAbort);
    }
  }
}
