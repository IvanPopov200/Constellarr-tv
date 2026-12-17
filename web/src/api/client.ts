// Ported from app/src/main/java/app/constellarr/tv/core/api/ApiClient.kt.
// All requests use redirect: "manual" so tokens and passwords are never forwarded to another host.

import {
  ApiError,
  type ApiErrorKind,
  type AuthorizedEndpoint,
  encodeUriComponentStrict,
  isAbortError,
} from "./types";
import { normalizeServerUrl } from "./urlSafety";

export type FetchLike = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

export interface ApiClientOptions {
  serverUrl: string;
  token?: string;
  fetchFn?: FetchLike;
  timeoutMs?: number;
  onAuthFailure?: (status: number) => void;
}

export interface RequestOptions {
  query?: Record<string, string | number | boolean | null | undefined>;
  signal?: AbortSignal;
  onHeaders?: (headers: Record<string, string>) => void;
}

export function buildApiUrl(
  serverUrl: string,
  path: string,
  query: Record<string, string | number | boolean | null | undefined> = {},
): string {
  const base = serverUrl.replace(/\/+$/, "");
  const parts: string[] = [];
  for (const [k, v] of Object.entries(query)) {
    if (v === null || v === undefined) continue;
    parts.push(`${encodeUriComponentStrict(k)}=${encodeUriComponentStrict(String(v))}`);
  }
  return parts.length === 0 ? `${base}/api/v1${path}` : `${base}/api/v1${path}?${parts.join("&")}`;
}

function canonicalBaseForApi(url: URL, apiSuffix: string): string | null {
  const plainPath = url.pathname.replace(/\/+$/, "");
  if (!plainPath.endsWith(apiSuffix)) return null;
  const basePath = plainPath.slice(0, plainPath.length - apiSuffix.length);
  const scheme = url.protocol.replace(/:$/, "");
  const defaultPort = scheme === "https" ? "443" : "80";
  const portPart = url.port && url.port !== defaultPort ? `:${url.port}` : "";
  const res = normalizeServerUrl(`${scheme}://${url.hostname}${portPart}${basePath}`);
  return res.ok ? res.value : null;
}

function movedToBase(requestUrl: string, location: string | null): string | null {
  if (!location || !location.trim()) return null;
  try {
    const from = new URL(requestUrl);
    const fromPlain = from.pathname.replace(/\/+$/, "");
    const apiIndex = fromPlain.lastIndexOf("/api/v1/");
    if (apiIndex < 0) return null;
    const apiSuffix = fromPlain.slice(apiIndex);

    const to = new URL(location, from);
    if (to.username || to.password) return null;
    const targetBase = canonicalBaseForApi(to, apiSuffix);
    if (!targetBase) return null;
    const sourceBase = canonicalBaseForApi(from, apiSuffix);
    return targetBase === sourceBase ? null : targetBase;
  } catch {
    return null;
  }
}

export function detectRedirect(
  requestUrl: string,
  statusCode: number,
  location: string | null,
  responseType?: ResponseType,
): ApiError | null {
  const isOpaqueRedirect = responseType === "opaqueredirect";
  if (!isOpaqueRedirect && (statusCode < 300 || statusCode > 399)) {
    return null;
  }
  const target = isOpaqueRedirect ? null : movedToBase(requestUrl, location);
  const message = target
    ? `This server address forwards to ${target}, which the app does not follow. Connect with that address instead.`
    : "The server redirects requests, and the app does not follow redirects. Check the address and any proxy in front of Constellarr.";
  return new ApiError("Redirected", message, statusCode);
}

function kindForStatus(status: number): ApiErrorKind {
  if (status === 401) return "Unauthorized";
  if (status === 403) return "Forbidden";
  if (status === 404) return "NotFound";
  if (status === 429) return "RateLimited";
  if (status >= 500 && status <= 599) return "Server";
  return "Invalid";
}

export function collectHeaders(headers: Headers): Record<string, string> {
  const out: Record<string, string> = {};
  headers.forEach((value, key) => {
    out[key] = value;
  });
  return out;
}

export function createTimeoutSignal(
  timeoutMs: number,
  externalSignal?: AbortSignal,
): { signal: AbortSignal; cleanup: () => void; didTimeout: () => boolean } {
  const controller = new AbortController();
  let timedOut = false;

  const onExternalAbort = () => {
    controller.abort();
  };

  if (externalSignal) {
    if (externalSignal.aborted) {
      controller.abort();
    } else {
      externalSignal.addEventListener("abort", onExternalAbort, { once: true });
    }
  }

  const timer = globalThis.setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, timeoutMs);

  return {
    signal: controller.signal,
    didTimeout: () => timedOut,
    cleanup: () => {
      globalThis.clearTimeout(timer);
      if (externalSignal) {
        externalSignal.removeEventListener("abort", onExternalAbort);
      }
    },
  };
}

export class ApiClient {
  readonly serverUrl: string;
  readonly fetchFn: FetchLike;
  readonly timeoutMs: number;
  private readonly token: string;
  private readonly onAuthFailure?: (status: number) => void;

  constructor(options: ApiClientOptions) {
    this.serverUrl = options.serverUrl;
    this.token = options.token ?? "";
    this.fetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init));
    this.timeoutMs = options.timeoutMs ?? 30_000;
    this.onAuthFailure = options.onAuthFailure;
  }

  private get authHeaders(): Record<string, string> {
    return this.token.trim().length > 0 ? { Authorization: `Bearer ${this.token}` } : {};
  }

  authorized(path: string): AuthorizedEndpoint {
    return {
      uri: buildApiUrl(this.serverUrl, path),
      headers: { ...this.authHeaders },
    };
  }

  withoutAuthCallback(): ApiClient {
    return new ApiClient({
      serverUrl: this.serverUrl,
      token: this.token,
      fetchFn: this.fetchFn,
      timeoutMs: this.timeoutMs,
      onAuthFailure: undefined,
    });
  }

  get<T>(path: string, options?: RequestOptions): Promise<T> {
    return this.execute<T>("GET", path, null, options);
  }

  post<T>(path: string, body?: unknown, options?: RequestOptions): Promise<T> {
    const serialized = body !== undefined ? JSON.stringify(body) : "{}";
    return this.execute<T>("POST", path, serialized, options);
  }

  put<T>(path: string, body?: unknown, options?: RequestOptions): Promise<T> {
    const serialized = body !== undefined ? JSON.stringify(body) : "{}";
    return this.execute<T>("PUT", path, serialized, options);
  }

  delete<T>(path: string, options?: RequestOptions): Promise<T> {
    return this.execute<T>("DELETE", path, null, options);
  }

  async postVoid(path: string, body?: unknown, options?: RequestOptions): Promise<void> {
    const serialized = body !== undefined ? JSON.stringify(body) : "{}";
    await this.execute<void>("POST", path, serialized, options, true);
  }

  async deleteVoid(path: string, options?: RequestOptions): Promise<void> {
    await this.execute<void>("DELETE", path, null, options, true);
  }

  private async execute<T>(
    method: string,
    path: string,
    bodyJson: string | null,
    options?: RequestOptions,
    expectVoid = false,
  ): Promise<T> {
    const url = buildApiUrl(this.serverUrl, path, options?.query);
    const headers: Record<string, string> = {
      ...this.authHeaders,
    };

    const init: RequestInit = {
      method,
      headers,
      credentials: "omit",
      redirect: "manual",
    };

    if (method !== "GET" && method !== "DELETE") {
      // Server refuses non-JSON writes, including empty ones.
      headers["Content-Type"] = "application/json; charset=utf-8";
      init.body = bodyJson ?? "{}";
    }

    const { signal, cleanup, didTimeout } = createTimeoutSignal(this.timeoutMs, options?.signal);
    init.signal = signal;

    let response: Response;
    try {
      response = await this.fetchFn(url, init);
    } catch (err) {
      cleanup();
      if (isAbortError(err) && !didTimeout() && options?.signal?.aborted) {
        throw err;
      }
      throw new ApiError("Network", "The server could not be reached.");
    }

    const redirectErr = detectRedirect(
      url,
      response.status,
      response.headers.get("Location"),
      response.type,
    );
    if (redirectErr) {
      cleanup();
      throw redirectErr;
    }

    let rawBody = "";
    try {
      rawBody = await response.text();
    } catch (err) {
      cleanup();
      if (isAbortError(err) && !didTimeout() && options?.signal?.aborted) {
        throw err;
      }
      throw new ApiError("Network", "The server could not be reached.");
    } finally {
      cleanup();
    }

    const respHeaders = collectHeaders(response.headers);
    let parsedJson: unknown = null;
    if (rawBody.trim().length > 0) {
      try {
        parsedJson = JSON.parse(rawBody);
      } catch {
        parsedJson = null;
      }
    }

    if (response.status < 200 || response.status > 299) {
      const serverMessage =
        parsedJson &&
        typeof parsedJson === "object" &&
        !Array.isArray(parsedJson) &&
        typeof (parsedJson as Record<string, unknown>).error === "string"
          ? String((parsedJson as Record<string, unknown>).error)
          : `The server answered ${response.status}.`;
      if (response.status === 401 || response.status === 403) {
        this.onAuthFailure?.(response.status);
      }
      throw new ApiError(
        kindForStatus(response.status),
        serverMessage,
        response.status,
        parsedJson,
        respHeaders,
      );
    }

    options?.onHeaders?.(respHeaders);

    if (expectVoid) {
      return undefined as T;
    }
    if (rawBody.trim().length === 0) {
      return null as T;
    }
    if (parsedJson === null && rawBody.trim() !== "null") {
      throw new ApiError(
        "Server",
        "The server sent a response the app could not read.",
        response.status,
        null,
        respHeaders,
      );
    }
    return parsedJson as T;
  }
}
