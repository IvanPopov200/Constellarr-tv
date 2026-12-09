// Shared HTTP/API types and helpers mirrored from core/api/ApiClient.kt.

export type ApiErrorKind =
  | "Network"
  | "Unauthorized"
  | "Forbidden"
  | "NotFound"
  | "RateLimited"
  | "Invalid"
  | "Server"
  | "Redirected";

export interface IndexerFailure {
  indexer: string;
  error: string;
  until?: string | null;
}

export interface AuthorizedEndpoint {
  uri: string;
  headers: Record<string, string>;
}

export class ApiError extends Error {
  readonly kind: ApiErrorKind;
  readonly status: number;
  readonly bodyJson: unknown;
  readonly headers: Record<string, string>;

  constructor(
    kind: ApiErrorKind,
    message: string,
    status = 0,
    bodyJson: unknown = null,
    headers: Record<string, string> = {},
  ) {
    super(message);
    this.name = "ApiError";
    this.kind = kind;
    this.status = status;
    this.bodyJson = bodyJson;
    this.headers = headers;
  }

  get errorCode(): string | null {
    if (this.bodyJson && typeof this.bodyJson === "object" && !Array.isArray(this.bodyJson)) {
      const code = (this.bodyJson as Record<string, unknown>).code;
      return typeof code === "string" ? code : null;
    }
    return null;
  }

  get missingPermission(): string | null {
    if (this.bodyJson && typeof this.bodyJson === "object" && !Array.isArray(this.bodyJson)) {
      const perm = (this.bodyJson as Record<string, unknown>).permission;
      return typeof perm === "string" ? perm : null;
    }
    return null;
  }

  header(name: string): string | null {
    return headerValue(this.headers, name);
  }

  booleanFlag(name: string): boolean {
    if (this.bodyJson && typeof this.bodyJson === "object" && !Array.isArray(this.bodyJson)) {
      return (this.bodyJson as Record<string, unknown>)[name] === true;
    }
    return false;
  }

  indexerFailures(): IndexerFailure[] {
    return parseIndexerFailures(this.header("X-Indexer-Failures"));
  }
}

export function headerValue(headers: Record<string, string>, name: string): string | null {
  const lower = name.toLowerCase();
  for (const [k, v] of Object.entries(headers)) {
    if (k.toLowerCase() === lower) {
      return v;
    }
  }
  return null;
}

export function encodeUriComponentStrict(value: string): string {
  return encodeURIComponent(value).replace(
    /[!'()*]/g,
    (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

export function parseIndexerFailures(headerVal: string | null | undefined): IndexerFailure[] {
  if (!headerVal || !headerVal.trim()) return [];
  try {
    const decoded = decodeURIComponent(headerVal);
    const parsed: unknown = JSON.parse(decoded);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === "object"))
      .map((item) => ({
        indexer: typeof item.indexer === "string" ? item.indexer : "",
        error: typeof item.error === "string" ? item.error : "",
        until: typeof item.until === "string" ? item.until : null,
      }));
  } catch {
    return [];
  }
}

export function isAbortError(err: unknown): boolean {
  return (
    err instanceof Error &&
    (err.name === "AbortError" || (typeof DOMException !== "undefined" && err instanceof DOMException && err.name === "AbortError"))
  );
}

/**
 * Redacts any scheme://... URL (which may carry a Jellyfin ApiKey query parameter)
 * from logs or user-facing error strings.
 */
export function redactStreamUrls(input: string): string {
  return input.replace(/[a-zA-Z][a-zA-Z0-9+.-]*:\/\/[^\s"'<>]+/g, "[redacted-url]");
}
