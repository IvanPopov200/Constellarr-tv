// Ported 1:1 from app/src/main/java/app/constellarr/tv/core/api/UrlSafety.kt.

import type { SavedConnection } from "../session/types";

export interface PairingLink {
  serverUrl: string;
  code: string;
}

export type ValidationResult<T> =
  | { ok: true; value: T }
  | { ok: false; error: string };

interface ParsedAuthority {
  scheme: string;
  host: string;
  v6: string | null;
  name: string | null;
  port: string | null;
  rest: string;
}

// ASCII-only host, IPv4, or bracketed IPv6 without a zone id.
const AUTHORITY_REGEX =
  /^(https?):\/\/(?:\[([\da-fA-F:.]+)\]|([A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*\.?))(?::(\d{1,5}))?(?=[/?#]|$)(.*)$/i;
const REST_PATH_REGEX = /^(\/[^?#\s]*)?$/;
const OCTET = "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
const IPV4_REGEX = new RegExp(`^${OCTET}\\.${OCTET}\\.${OCTET}\\.${OCTET}$`);
const IPV6_QUAD_REGEX = /^(.*:)(\d+\.[\d.]+)$/;
const IPV6_GROUP_REGEX = /^[\da-fA-F]{1,4}$/;
const HEX_LITERAL_REGEX = /^0x[\da-f]+$/;

function isUnreservedAscii(code: number): boolean {
  return (
    (code >= 0x41 && code <= 0x5a) ||
    (code >= 0x61 && code <= 0x7a) ||
    (code >= 0x30 && code <= 0x39) ||
    code === 0x2d || // -
    code === 0x2e || // .
    code === 0x5f || // _
    code === 0x7e // ~
  );
}

function isPathUnescapedAscii(code: number): boolean {
  return (
    isUnreservedAscii(code) ||
    code === 0x21 || // !
    code === 0x24 || // $
    code === 0x26 || // &
    code === 0x27 || // '
    code === 0x28 || // (
    code === 0x29 || // )
    code === 0x2a || // *
    code === 0x2b || // +
    code === 0x2c || // ,
    code === 0x3b || // ;
    code === 0x3d || // =
    code === 0x3a || // :
    code === 0x40 // @
  );
}

function hexDigit(ch: string): number {
  const code = ch.charCodeAt(0);
  if (code >= 0x30 && code <= 0x39) return code - 0x30;
  if (code >= 0x61 && code <= 0x66) return code - 0x61 + 10;
  if (code >= 0x41 && code <= 0x46) return code - 0x41 + 10;
  return -1;
}

const utf8Encoder = new TextEncoder();
const strictUtf8Decoder = new TextDecoder("utf-8", { fatal: true });

export function decodePercentUtf8(input: string): string {
  const bytes: number[] = [];
  let i = 0;
  while (i < input.length) {
    const ch = input.charAt(i);
    if (ch === "%") {
      if (i + 2 >= input.length) {
        throw new Error("Incomplete percent escape");
      }
      const hi = hexDigit(input.charAt(i + 1));
      const lo = hexDigit(input.charAt(i + 2));
      if (hi < 0 || lo < 0) {
        throw new Error("Invalid percent escape");
      }
      bytes.push((hi << 4) | lo);
      i += 3;
    } else {
      const code = input.charCodeAt(i);
      if (code >= 0xd800 && code <= 0xdbff) {
        if (i + 1 >= input.length) {
          throw new Error("Unpaired surrogate");
        }
        const low = input.charCodeAt(i + 1);
        if (low < 0xdc00 || low > 0xdfff) {
          throw new Error("Unpaired surrogate");
        }
        const encoded = utf8Encoder.encode(input.slice(i, i + 2));
        for (const b of encoded) bytes.push(b);
        i += 2;
      } else if (code >= 0xdc00 && code <= 0xdfff) {
        throw new Error("Unpaired surrogate");
      } else {
        const encoded = utf8Encoder.encode(ch);
        for (const b of encoded) bytes.push(b);
        i += 1;
      }
    }
  }
  return strictUtf8Decoder.decode(new Uint8Array(bytes));
}

function canonicalizeSegment(segment: string): string {
  const decoded = decodePercentUtf8(segment);
  if (decoded.length === 0 || decoded === "." || decoded === "..") {
    throw new Error("Invalid path segment");
  }
  for (let idx = 0; idx < decoded.length; idx++) {
    const code = decoded.charCodeAt(idx);
    if (decoded.charAt(idx) === "/" || decoded.charAt(idx) === "\\" || code <= 0x1f || code === 0x7f) {
      throw new Error("Disallowed path character");
    }
  }

  let out = "";
  let i = 0;
  while (i < segment.length) {
    const ch = segment.charAt(i);
    if (ch === "%") {
      const hi = hexDigit(segment.charAt(i + 1));
      const lo = hexDigit(segment.charAt(i + 2));
      const byteVal = (hi << 4) | lo;
      // RFC 3986 §6.2.2: decode unreserved escapes; keep reserved/non-ASCII escapes uppercase.
      if (isUnreservedAscii(byteVal)) {
        out += String.fromCharCode(byteVal);
      } else {
        out += `%${segment.charAt(i + 1).toUpperCase()}${segment.charAt(i + 2).toUpperCase()}`;
      }
      i += 3;
    } else {
      const code = segment.charCodeAt(i);
      const step = code >= 0xd800 && code <= 0xdbff ? 2 : 1;
      const slice = segment.slice(i, i + step);
      const cp = slice.codePointAt(0) ?? 0;
      if (cp < 0x80 && isPathUnescapedAscii(cp)) {
        out += slice;
      } else {
        const utf8 = utf8Encoder.encode(slice);
        for (const b of utf8) {
          out += `%${b.toString(16).toUpperCase().padStart(2, "0")}`;
        }
      }
      i += step;
    }
  }
  return out;
}

function canonicalPath(path: string): string | null {
  if (path.length === 0) return "";
  try {
    const segments = path.slice(1).split("/");
    let result = "";
    for (const seg of segments) {
      result += `/${canonicalizeSegment(seg)}`;
    }
    return result;
  } catch {
    return null;
  }
}

function ipv6Groups(text: string): number[] | null {
  const quadMatch = IPV6_QUAD_REGEX.exec(text);
  let expandedText = text;
  if (quadMatch) {
    const prefix = quadMatch[1] ?? "";
    const v4Part = quadMatch[2] ?? "";
    const v4Match = IPV4_REGEX.exec(v4Part);
    if (!v4Match) return null;
    const a = Number(v4Match[1]);
    const b = Number(v4Match[2]);
    const c = Number(v4Match[3]);
    const d = Number(v4Match[4]);
    expandedText = `${prefix}${((a << 8) | b).toString(16)}:${((c << 8) | d).toString(16)}`;
  }

  const halves = expandedText.split("::");
  if (halves.length > 2) return null;
  const firstHalf = halves[0] ?? "";
  const head = firstHalf.length === 0 ? [] : firstHalf.split(":");
  const tail =
    halves.length === 2
      ? (halves[1] ?? "").length === 0
        ? []
        : (halves[1] ?? "").split(":")
      : null;

  const missing = 8 - head.length - (tail ? tail.length : 0);
  if (tail !== null) {
    if (missing < 1) return null;
  } else if (missing !== 0) {
    return null;
  }

  const rawGroups = [...head];
  if (tail !== null) {
    for (let k = 0; k < missing; k++) rawGroups.push("0");
    rawGroups.push(...tail);
  }

  const result: number[] = [];
  for (let idx = 0; idx < 8; idx++) {
    const group = rawGroups[idx] ?? "";
    if (!IPV6_GROUP_REGEX.test(group)) return null;
    result.push(parseInt(group, 16));
  }
  return result;
}

function parseAuthority(url: string): ParsedAuthority | null {
  const match = AUTHORITY_REGEX.exec(url);
  if (!match) return null;
  const scheme = (match[1] ?? "").toLowerCase();
  const v6 = match[2] && match[2].length > 0 ? match[2].toLowerCase() : null;
  const name = match[3] && match[3].length > 0 ? match[3].toLowerCase() : null;
  const port = match[4] && match[4].length > 0 ? match[4] : null;
  const rest = match[5] ?? "";

  if (v6 !== null && ipv6Groups(v6) === null) return null;
  if (port !== null) {
    const portNum = Number(port);
    if (!Number.isInteger(portNum) || portNum < 1 || portNum > 65535) return null;
  }

  const host = v6 !== null ? `[${v6}]` : (name ?? "");
  return { scheme, host, v6, name, port, rest };
}

export function normalizeServerUrl(input: string): ValidationResult<string> {
  const trimmed = input.trim();
  if (trimmed.length === 0) {
    return { ok: false, error: "Enter the address of your Constellarr server." };
  }
  const parsed = parseAuthority(trimmed);
  if (!parsed || !REST_PATH_REGEX.test(parsed.rest)) {
    return {
      ok: false,
      error: "Enter a full address, for example http://192.168.1.10:8080.",
    };
  }
  const withoutTrailingSlashes = parsed.rest.replace(/\/+$/, "");
  const path = canonicalPath(withoutTrailingSlashes);
  if (path === null) {
    return {
      ok: false,
      error:
        "Use the address with a plain base path, such as /constellarr, without . or .. parts or encoded separators like %2F.",
    };
  }
  const portPart = parsed.port ? `:${parsed.port}` : "";
  return { ok: true, value: `${parsed.scheme}://${parsed.host}${portPart}${path}` };
}

function isPrivateV4(a: number, b: number): boolean {
  return (
    a === 10 ||
    a === 127 ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 100 && b >= 64 && b <= 127)
  );
}

function isPrivateHost(parsed: ParsedAuthority): boolean {
  if (parsed.v6 !== null) {
    const g = ipv6Groups(parsed.v6);
    if (!g) return false;
    const zeros = (count: number) => {
      for (let i = 0; i < count; i++) {
        if (g[i] !== 0) return false;
      }
      return true;
    };
    const g0 = g[0] ?? 0;
    const g5 = g[5] ?? 0;
    const g6 = g[6] ?? 0;
    const g7 = g[7] ?? 0;
    if (zeros(5) && g5 === 0xffff) {
      return isPrivateV4(g6 >>> 8, g6 & 0xff);
    }
    return (
      (zeros(7) && g7 === 1) ||
      (g0 & 0xfe00) === 0xfc00 ||
      (g0 & 0xffc0) === 0xfe80
    );
  }

  const host = (parsed.name ?? "").replace(/\.$/, "");
  const v4Match = IPV4_REGEX.exec(host);
  if (v4Match) {
    return isPrivateV4(Number(v4Match[1]), Number(v4Match[2]));
  }
  if (
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host.endsWith(".local") ||
    host.endsWith(".ts.net")
  ) {
    return true;
  }
  // Single-label local/Docker hostnames (e.g. "jellyfin", "nas"), excluding numeric/hex IP literals.
  return (
    !host.includes(".") &&
    host.length > 0 &&
    !/^\d+$/.test(host) &&
    !HEX_LITERAL_REGEX.test(host)
  );
}

export function sendsInTheClear(serverUrl: string): boolean {
  if (!/^http:/i.test(serverUrl)) return false;
  const parsed = parseAuthority(serverUrl);
  if (!parsed) return true;
  return !isPrivateHost(parsed);
}

export function normalizePairingCode(raw: string): string {
  return raw.replace(/[\s-]/g, "").toUpperCase();
}

export function parseSetupText(raw: string): ValidationResult<SavedConnection> {
  let payload: unknown;
  try {
    payload = JSON.parse(raw);
  } catch {
    return {
      ok: false,
      error: "That is not a Constellarr connection. Copy setup from the web app and paste it again.",
    };
  }
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return {
      ok: false,
      error: "That is not a Constellarr connection. Copy setup from the web app and paste it again.",
    };
  }
  const obj = payload as Record<string, unknown>;
  const version = obj.version;
  const serverURL = typeof obj.serverURL === "string" ? obj.serverURL : "";
  const token = typeof obj.token === "string" ? obj.token : "";
  if (version !== 1 || !serverURL.trim() || !token.trim()) {
    return {
      ok: false,
      error: "That connection is from a version of Constellarr this app does not understand.",
    };
  }
  const normalized = normalizeServerUrl(serverURL);
  if (!normalized.ok) return normalized;
  return {
    ok: true,
    value: { serverUrl: normalized.value, token, minted: false },
  };
}

export function parsePastedToken(
  raw: string,
  fallbackServerUrl: string,
): ValidationResult<SavedConnection> {
  const text = raw.trim();
  if (text.length === 0) {
    return { ok: false, error: "Enter an API token or paste setup text." };
  }
  if (!text.startsWith("{")) {
    const normalized = normalizeServerUrl(fallbackServerUrl);
    if (!normalized.ok) return normalized;
    return {
      ok: true,
      value: { serverUrl: normalized.value, token: text, minted: false },
    };
  }
  const parsed = parseSetupText(text);
  if (!parsed.ok) return parsed;
  if (!fallbackServerUrl.trim()) return parsed;
  const confirmed = normalizeServerUrl(fallbackServerUrl);
  if (!confirmed.ok) return confirmed;
  if (parsed.value.serverUrl !== confirmed.value) {
    return {
      ok: false,
      error: `This setup text is for ${parsed.value.serverUrl}. Change the server to that address first, or copy setup for ${confirmed.value}.`,
    };
  }
  return parsed;
}

export function parsePairingLink(
  server: string | null | undefined,
  code: string | null | undefined,
): ValidationResult<PairingLink> | null {
  if (server == null && code == null) return null;
  const normalizedServer = server != null ? normalizeServerUrl(server) : null;
  const normalizedCode = code != null ? normalizePairingCode(code) : "";
  if (!normalizedServer || !normalizedServer.ok || normalizedCode.length === 0) {
    return {
      ok: false,
      error:
        "This link is not a complete Connect a phone link. Show the code again in the web app, or enter the address below.",
    };
  }
  return {
    ok: true,
    value: { serverUrl: normalizedServer.value, code: normalizedCode },
  };
}

export function deviceDisplayName(name: string | null | undefined, fallback = "Smart TV"): string {
  const trimmed = (name ?? "").trim().slice(0, 64);
  return trimmed.length > 0 ? trimmed : fallback;
}
