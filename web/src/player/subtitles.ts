import type { FetchLike } from "../api/client";
import type { ExternalSubtitle } from "../api/playback";
import { isAbortError, redactStreamUrls } from "../api/types";

export interface SubtitleCue {
  startSeconds: number;
  endSeconds: number;
  text: string;
  alignment?: number;
  style?: string;
}

export interface PgsBitmapObject {
  objectId: number;
  x: number;
  y: number;
  width: number;
  height: number;
  rgba: Uint8ClampedArray;
}

export interface PgsBitmapCue {
  startSeconds: number;
  endSeconds: number;
  videoWidth: number;
  videoHeight: number;
  objects: PgsBitmapObject[];
}

const MAX_CANVAS_WIDTH = 1920;
const MAX_CANVAS_HEIGHT = 1080;

// ---------------------------------------------------------------------------
// SRT & WebVTT parsers
// ---------------------------------------------------------------------------

function normalizeLineEndings(input: string): string {
  return input.replace(/^\uFEFF/, "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
}

function decodeHtmlEntities(input: string): string {
  return input
    .replace(/&nbsp;/gi, "\u00A0")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/&apos;/gi, "'")
    .replace(/&amp;/gi, "&");
}

function parseSrtOrVttTimestamp(raw: string): number | null {
  const trimmed = raw.trim();
  // Match HH:MM:SS,mmm or HH:MM:SS.mmm or MM:SS.mmm
  const hms = /^(\d{1,3}):(\d{2}):(\d{2})[.,](\d{1,3})$/.exec(trimmed);
  if (hms) {
    const hours = Number(hms[1]);
    const minutes = Number(hms[2]);
    const seconds = Number(hms[3]);
    const msStr = (hms[4] ?? "0").padEnd(3, "0");
    const millis = Number(msStr);
    if (!Number.isFinite(hours) || !Number.isFinite(minutes) || !Number.isFinite(seconds) || !Number.isFinite(millis)) {
      return null;
    }
    return hours * 3600 + minutes * 60 + seconds + millis / 1000;
  }

  const ms = /^(\d{1,3}):(\d{2})[.,](\d{1,3})$/.exec(trimmed);
  if (ms) {
    const minutes = Number(ms[1]);
    const seconds = Number(ms[2]);
    const msStr = (ms[3] ?? "0").padEnd(3, "0");
    const millis = Number(msStr);
    if (!Number.isFinite(minutes) || !Number.isFinite(seconds) || !Number.isFinite(millis)) {
      return null;
    }
    return minutes * 60 + seconds + millis / 1000;
  }
  return null;
}

function cleanCueMarkup(rawText: string): string {
  const withoutOverride = rawText.replace(/\{[^}]*\}/g, "");
  const withoutTags = withoutOverride.replace(/<\/?[a-zA-Z0-9._:-]+(?:\s+[^>]*)?>/g, "");
  const decoded = decodeHtmlEntities(withoutTags);
  return decoded
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => line.length > 0)
    .join("\n")
    .trim();
}

export function parseSrt(text: string): SubtitleCue[] {
  const normalized = normalizeLineEndings(text);
  const blocks = normalized.split(/\n{2,}/);
  const cues: SubtitleCue[] = [];

  for (const block of blocks) {
    const lines = block
      .split("\n")
      .map((l) => l.trimEnd())
      .filter((l, idx, arr) => l.trim().length > 0 || (idx > 0 && idx < arr.length - 1));
    if (lines.length < 2) continue;

    let timeLineIdx = -1;
    for (let i = 0; i < Math.min(2, lines.length); i++) {
      if ((lines[i] ?? "").includes("-->")) {
        timeLineIdx = i;
        break;
      }
    }
    if (timeLineIdx < 0) continue;

    const timeLine = lines[timeLineIdx] ?? "";
    const arrowIdx = timeLine.indexOf("-->");
    const startRaw = timeLine.slice(0, arrowIdx).trim();
    const endPart = timeLine.slice(arrowIdx + 3).trim();
    const endRaw = (endPart.split(/\s+/)[0] ?? "").trim();

    const startSeconds = parseSrtOrVttTimestamp(startRaw);
    const endSeconds = parseSrtOrVttTimestamp(endRaw);
    if (startSeconds === null || endSeconds === null || endSeconds <= startSeconds) continue;

    const payload = cleanCueMarkup(lines.slice(timeLineIdx + 1).join("\n"));
    if (!payload) continue;

    cues.push({
      startSeconds,
      endSeconds,
      text: payload,
      alignment: 2,
    });
  }

  cues.sort((a, b) => a.startSeconds - b.startSeconds);
  return cues;
}

export function parseWebVtt(text: string): SubtitleCue[] {
  const normalized = normalizeLineEndings(text);
  const blocks = normalized.split(/\n{2,}/);
  const cues: SubtitleCue[] = [];

  for (const block of blocks) {
    const trimmedBlock = block.trim();
    if (!trimmedBlock) continue;
    if (
      /^WEBVTT(?:\s|$)/i.test(trimmedBlock) ||
      /^NOTE(?:\s|$)/i.test(trimmedBlock) ||
      /^STYLE(?:\s|$)/i.test(trimmedBlock) ||
      /^REGION(?:\s|$)/i.test(trimmedBlock)
    ) {
      continue;
    }

    const lines = block.split("\n");
    let timeLineIdx = -1;
    for (let i = 0; i < Math.min(2, lines.length); i++) {
      if ((lines[i] ?? "").includes("-->")) {
        timeLineIdx = i;
        break;
      }
    }
    if (timeLineIdx < 0) continue;

    const timeLine = lines[timeLineIdx] ?? "";
    const arrowIdx = timeLine.indexOf("-->");
    const startRaw = timeLine.slice(0, arrowIdx).trim();
    const endPart = timeLine.slice(arrowIdx + 3).trim();
    const endTokens = endPart.split(/\s+/);
    const endRaw = (endTokens[0] ?? "").trim();

    const startSeconds = parseSrtOrVttTimestamp(startRaw);
    const endSeconds = parseSrtOrVttTimestamp(endRaw);
    if (startSeconds === null || endSeconds === null || endSeconds <= startSeconds) continue;

    // Strip WebVTT inline cue timestamp tags like <00:01:02.345> before markup cleanup.
    const rawPayload = lines
      .slice(timeLineIdx + 1)
      .join("\n")
      .replace(/<\d{1,2}:\d{2}(?::\d{2})?\.\d{3}>/g, "");
    const payload = cleanCueMarkup(rawPayload);
    if (!payload) continue;

    cues.push({
      startSeconds,
      endSeconds,
      text: payload,
      alignment: 2,
    });
  }

  cues.sort((a, b) => a.startSeconds - b.startSeconds);
  return cues;
}

// ---------------------------------------------------------------------------
// Blu-ray PGS (Presentation Graphic Stream) binary decoder & canvas renderer
// ---------------------------------------------------------------------------

interface PgsCompositionObject {
  objectId: number;
  windowId: number;
  cropped: boolean;
  x: number;
  y: number;
  cropX: number;
  cropY: number;
  cropWidth: number;
  cropHeight: number;
}

interface PgsPcsState {
  ptsSeconds: number;
  videoWidth: number;
  videoHeight: number;
  compositionState: number;
  paletteId: number;
  objects: PgsCompositionObject[];
}

interface PgsWindow {
  windowId: number;
  x: number;
  y: number;
  width: number;
  height: number;
}

interface PgsObjectBuffer {
  objectId: number;
  width: number;
  height: number;
  chunks: Uint8Array[];
  totalLength: number;
}

// Self-contained pure decoder (zero free variables) so it can be serialized directly into
// an inline file://-safe Blob Web Worker as well as executed synchronously in tests.
function decodePgsBinary(bytes: Uint8Array): PgsBitmapCue[] {
  const SEG_PDS = 0x14;
  const SEG_ODS = 0x15;
  const SEG_PCS = 0x16;
  const SEG_WDS = 0x17;
  const SEG_END = 0x80;
  const DEFAULT_WIDTH = 1920;
  const DEFAULT_HEIGHT = 1080;
  const DEFAULT_DURATION_SEC = 5;

  const readUint16BE = (data: Uint8Array, offset: number): number =>
    ((data[offset] ?? 0) << 8) | (data[offset + 1] ?? 0);

  const readUint24BE = (data: Uint8Array, offset: number): number =>
    ((data[offset] ?? 0) << 16) | ((data[offset + 1] ?? 0) << 8) | (data[offset + 2] ?? 0);

  const readUint32BE = (data: Uint8Array, offset: number): number =>
    (((data[offset] ?? 0) << 24) |
      ((data[offset + 1] ?? 0) << 16) |
      ((data[offset + 2] ?? 0) << 8) |
      (data[offset + 3] ?? 0)) >>>
    0;

  const clampByte = (value: number): number => {
    if (value <= 0) return 0;
    if (value >= 255) return 255;
    return Math.round(value);
  };

  const yCbCrToRgba = (
    yRaw: number,
    crRaw: number,
    cbRaw: number,
    alpha: number,
    isHd: boolean,
  ): [number, number, number, number] => {
    const y = 1.164383 * (yRaw - 16);
    const cr = crRaw - 128;
    const cb = cbRaw - 128;
    if (isHd) {
      return [
        clampByte(y + 1.792741 * cr),
        clampByte(y - 0.213249 * cb - 0.532909 * cr),
        clampByte(y + 2.112402 * cb),
        clampByte(alpha),
      ];
    }
    return [
      clampByte(y + 1.596027 * cr),
      clampByte(y - 0.391762 * cb - 0.812968 * cr),
      clampByte(y + 2.017232 * cb),
      clampByte(alpha),
    ];
  };

  const concatChunks = (chunks: Uint8Array[], totalLength: number): Uint8Array => {
    if (chunks.length === 1 && chunks[0]) return chunks[0];
    const merged = new Uint8Array(totalLength);
    let pos = 0;
    for (let i = 0; i < chunks.length; i++) {
      const chunk = chunks[i];
      if (!chunk) continue;
      merged.set(chunk, pos);
      pos += chunk.length;
    }
    return merged;
  };

  const decodePgsRleBitmap = (
    rle: Uint8Array,
    width: number,
    height: number,
    palette: Uint8ClampedArray,
  ): Uint8ClampedArray => {
    const rgba = new Uint8ClampedArray(width * height * 4);
    if (width <= 0 || height <= 0) return rgba;

    let offset = 0;
    let x = 0;
    let y = 0;

    const writeRun = (count: number, colorIndex: number) => {
      if (y >= height || count <= 0) return;
      const pBase = (colorIndex & 0xff) * 4;
      const r = palette[pBase] ?? 0;
      const g = palette[pBase + 1] ?? 0;
      const b = palette[pBase + 2] ?? 0;
      const a = palette[pBase + 3] ?? 0;

      const endX = Math.min(width, x + count);
      let dst = (y * width + x) * 4;
      for (let px = x; px < endX; px++) {
        rgba[dst] = r;
        rgba[dst + 1] = g;
        rgba[dst + 2] = b;
        rgba[dst + 3] = a;
        dst += 4;
      }
      x += count;
    };

    while (offset < rle.length && y < height) {
      const byte0 = rle[offset++] ?? 0;
      if (byte0 !== 0) {
        writeRun(1, byte0);
        continue;
      }
      if (offset >= rle.length) break;
      const flag = rle[offset++] ?? 0;
      if (flag === 0) {
        x = 0;
        y += 1;
        continue;
      }
      const op = flag & 0xc0;
      if (op === 0x00) {
        writeRun(flag & 0x3f, 0);
      } else if (op === 0x40) {
        if (offset >= rle.length) break;
        writeRun(((flag & 0x3f) << 8) | (rle[offset++] ?? 0), 0);
      } else if (op === 0x80) {
        if (offset >= rle.length) break;
        writeRun(flag & 0x3f, rle[offset++] ?? 0);
      } else {
        if (offset + 1 >= rle.length) break;
        const low = rle[offset++] ?? 0;
        const color = rle[offset++] ?? 0;
        writeRun(((flag & 0x3f) << 8) | low, color);
      }
    }
    return rgba;
  };

  const cropRgba = (
    source: Uint8ClampedArray,
    srcWidth: number,
    srcHeight: number,
    cropX: number,
    cropY: number,
    cropWidth: number,
    cropHeight: number,
  ): { width: number; height: number; rgba: Uint8ClampedArray } => {
    const safeX = Math.max(0, Math.min(srcWidth, cropX));
    const safeY = Math.max(0, Math.min(srcHeight, cropY));
    const safeW = Math.max(0, Math.min(srcWidth - safeX, cropWidth));
    const safeH = Math.max(0, Math.min(srcHeight - safeY, cropHeight));
    const out = new Uint8ClampedArray(safeW * safeH * 4);
    for (let row = 0; row < safeH; row++) {
      const srcStart = ((safeY + row) * srcWidth + safeX) * 4;
      const dstStart = row * safeW * 4;
      out.set(source.subarray(srcStart, srcStart + safeW * 4), dstStart);
    }
    return { width: safeW, height: safeH, rgba: out };
  };

  const cues: PgsBitmapCue[] = [];
  const palettes = new Map<number, Uint8ClampedArray>();
  const objects = new Map<number, PgsObjectBuffer>();
  const windows = new Map<number, PgsWindow>();

  let activePcs: PgsPcsState | null = null;
  let videoHeightHint = DEFAULT_HEIGHT;
  let openCue: PgsBitmapCue | null = null;

  let offset = 0;
  while (offset + 13 <= bytes.length) {
    if (bytes[offset] !== 0x50 || bytes[offset + 1] !== 0x47) {
      offset += 1;
      continue;
    }

    const pts = readUint32BE(bytes, offset + 2);
    const segmentType = bytes[offset + 10] ?? 0;
    const segmentSize = readUint16BE(bytes, offset + 11);
    const payloadStart = offset + 13;
    const payloadEnd = payloadStart + segmentSize;
    if (payloadEnd > bytes.length) break;

    const payload = bytes.subarray(payloadStart, payloadEnd);
    const ptsSeconds = pts / 90_000;

    if (segmentType === SEG_PCS) {
      if (payload.length >= 11) {
        const videoWidth = readUint16BE(payload, 0);
        const videoHeight = readUint16BE(payload, 2);
        if (videoHeight > 0) videoHeightHint = videoHeight;
        const compositionState = payload[7] ?? 0;
        const paletteId = payload[9] ?? 0;
        const numObjects = payload[10] ?? 0;

        if (compositionState === 0x80) {
          palettes.clear();
          objects.clear();
          windows.clear();
        }

        const compObjects: PgsCompositionObject[] = [];
        let pos = 11;
        for (let i = 0; i < numObjects && pos + 8 <= payload.length; i++) {
          const objectId = readUint16BE(payload, pos);
          const windowId = payload[pos + 2] ?? 0;
          const cropped = ((payload[pos + 3] ?? 0) & 0x40) !== 0;
          const x = readUint16BE(payload, pos + 4);
          const y = readUint16BE(payload, pos + 6);
          pos += 8;

          let cropX = 0;
          let cropY = 0;
          let cropWidth = 0;
          let cropHeight = 0;
          if (cropped && pos + 8 <= payload.length) {
            cropX = readUint16BE(payload, pos);
            cropY = readUint16BE(payload, pos + 2);
            cropWidth = readUint16BE(payload, pos + 4);
            cropHeight = readUint16BE(payload, pos + 6);
            pos += 8;
          }

          compObjects.push({
            objectId,
            windowId,
            cropped,
            x,
            y,
            cropX,
            cropY,
            cropWidth,
            cropHeight,
          });
        }

        activePcs = {
          ptsSeconds,
          videoWidth: videoWidth > 0 ? videoWidth : DEFAULT_WIDTH,
          videoHeight: videoHeight > 0 ? videoHeight : DEFAULT_HEIGHT,
          compositionState,
          paletteId,
          objects: compObjects,
        };
      }
    } else if (segmentType === SEG_WDS) {
      if (payload.length >= 1) {
        const numWindows = payload[0] ?? 0;
        let pos = 1;
        for (let i = 0; i < numWindows && pos + 9 <= payload.length; i++) {
          const windowId = payload[pos] ?? 0;
          windows.set(windowId, {
            windowId,
            x: readUint16BE(payload, pos + 1),
            y: readUint16BE(payload, pos + 3),
            width: readUint16BE(payload, pos + 5),
            height: readUint16BE(payload, pos + 7),
          });
          pos += 9;
        }
      }
    } else if (segmentType === SEG_PDS) {
      if (payload.length >= 2) {
        const paletteId = payload[0] ?? 0;
        const existing = palettes.get(paletteId);
        const table = existing ? new Uint8ClampedArray(existing) : new Uint8ClampedArray(256 * 4);
        const isHd = videoHeightHint > 576;

        let pos = 2;
        while (pos + 5 <= payload.length) {
          const entryId = payload[pos] ?? 0;
          const rgbaTuple = yCbCrToRgba(
            payload[pos + 1] ?? 0,
            payload[pos + 2] ?? 128,
            payload[pos + 3] ?? 128,
            payload[pos + 4] ?? 0,
            isHd,
          );
          const dst = entryId * 4;
          table[dst] = rgbaTuple[0];
          table[dst + 1] = rgbaTuple[1];
          table[dst + 2] = rgbaTuple[2];
          table[dst + 3] = rgbaTuple[3];
          pos += 5;
        }
        palettes.set(paletteId, table);
      }
    } else if (segmentType === SEG_ODS) {
      if (payload.length >= 4) {
        const objectId = readUint16BE(payload, 0);
        const isFirst = ((payload[3] ?? 0) & 0x80) !== 0;

        if (isFirst) {
          if (payload.length >= 11) {
            void readUint24BE(payload, 4);
            const width = readUint16BE(payload, 7);
            const height = readUint16BE(payload, 9);
            const rleChunk = payload.subarray(11);
            objects.set(objectId, {
              objectId,
              width,
              height,
              chunks: [rleChunk],
              totalLength: rleChunk.length,
            });
          }
        } else {
          const existing = objects.get(objectId);
          if (existing) {
            const rleChunk = payload.subarray(4);
            existing.chunks.push(rleChunk);
            existing.totalLength += rleChunk.length;
          }
        }
      }
    } else if (segmentType === SEG_END) {
      if (activePcs) {
        if (openCue) {
          openCue.endSeconds = Math.max(openCue.startSeconds, activePcs.ptsSeconds);
          openCue = null;
        }

        if (activePcs.objects.length > 0) {
          const palette = palettes.get(activePcs.paletteId) ?? new Uint8ClampedArray(256 * 4);
          const renderedObjects: PgsBitmapObject[] = [];

          for (let i = 0; i < activePcs.objects.length; i++) {
            const comp = activePcs.objects[i];
            if (!comp) continue;
            const objBuf = objects.get(comp.objectId);
            if (!objBuf || objBuf.width <= 0 || objBuf.height <= 0) continue;
            const rleBytes = concatChunks(objBuf.chunks, objBuf.totalLength);
            const fullRgba = decodePgsRleBitmap(rleBytes, objBuf.width, objBuf.height, palette);

            if (comp.cropped && comp.cropWidth > 0 && comp.cropHeight > 0) {
              const cropped = cropRgba(
                fullRgba,
                objBuf.width,
                objBuf.height,
                comp.cropX,
                comp.cropY,
                comp.cropWidth,
                comp.cropHeight,
              );
              if (cropped.width > 0 && cropped.height > 0) {
                renderedObjects.push({
                  objectId: comp.objectId,
                  x: comp.x,
                  y: comp.y,
                  width: cropped.width,
                  height: cropped.height,
                  rgba: cropped.rgba,
                });
              }
            } else {
              renderedObjects.push({
                objectId: comp.objectId,
                x: comp.x,
                y: comp.y,
                width: objBuf.width,
                height: objBuf.height,
                rgba: fullRgba,
              });
            }
          }

          if (renderedObjects.length > 0) {
            const cue: PgsBitmapCue = {
              startSeconds: activePcs.ptsSeconds,
              endSeconds: activePcs.ptsSeconds + DEFAULT_DURATION_SEC,
              videoWidth: activePcs.videoWidth,
              videoHeight: activePcs.videoHeight,
              objects: renderedObjects,
            };
            cues.push(cue);
            openCue = cue;
          }
        }
        activePcs = null;
      }
    }

    offset = payloadEnd;
  }

  cues.sort((a, b) => a.startSeconds - b.startSeconds);
  return cues;
}

export class PgsDecoder {
  decode(bytes: Uint8Array): PgsBitmapCue[] {
    return decodePgsBinary(bytes);
  }
}

/**
 * Decodes Blu-ray PGS bitmaps in an inline Blob Web Worker (file://-safe on Tizen & webOS)
 * so large .sup files never stall 10-foot remote navigation or video frames.
 * Falls back cleanly to direct decoding in workerless environments (e.g. unit tests).
 */
export async function decodePgsOffThread(
  bytes: Uint8Array,
  signal?: AbortSignal,
): Promise<PgsBitmapCue[]> {
  if (signal?.aborted) return [];

  const canUseWorker =
    typeof Worker !== "undefined" &&
    typeof Blob !== "undefined" &&
    typeof URL !== "undefined" &&
    typeof URL.createObjectURL === "function";

  if (!canUseWorker) {
    return decodePgsBinary(bytes);
  }

  const workerSource =
    "var decodePgsBinary = " +
    decodePgsBinary.toString() +
    ";\n" +
    "self.onmessage = function(ev) {\n" +
    "  try {\n" +
    "    var cues = decodePgsBinary(new Uint8Array(ev.data));\n" +
    "    var transfers = [];\n" +
    "    for (var i = 0; i < cues.length; i++) {\n" +
    "      var objs = cues[i].objects;\n" +
    "      for (var j = 0; j < objs.length; j++) {\n" +
    "        transfers.push(objs[j].rgba.buffer);\n" +
    "      }\n" +
    "    }\n" +
    "    self.postMessage({ ok: true, cues: cues }, transfers);\n" +
    "  } catch (err) {\n" +
    "    self.postMessage({ ok: false, error: err && err.message ? err.message : 'PGS decode failed' });\n" +
    "  }\n" +
    "};\n";

  let blobUrl: string | null = null;
  let worker: Worker | null = null;

  try {
    blobUrl = URL.createObjectURL(new Blob([workerSource], { type: "application/javascript" }));
    worker = new Worker(blobUrl);
  } catch {
    if (blobUrl) URL.revokeObjectURL(blobUrl);
    return decodePgsBinary(bytes);
  }

  const activeWorker = worker;
  const activeUrl = blobUrl;

  return new Promise<PgsBitmapCue[]>((resolve, reject) => {
    const cleanup = () => {
      if (signal) signal.removeEventListener("abort", onAbort);
      activeWorker.terminate();
      URL.revokeObjectURL(activeUrl);
    };

    const onAbort = () => {
      cleanup();
      resolve([]);
    };

    if (signal) {
      if (signal.aborted) {
        onAbort();
        return;
      }
      signal.addEventListener("abort", onAbort, { once: true });
    }

    activeWorker.onmessage = (ev: MessageEvent<{ ok: boolean; cues?: PgsBitmapCue[]; error?: string }>) => {
      cleanup();
      if (ev.data?.ok && Array.isArray(ev.data.cues)) {
        resolve(ev.data.cues);
      } else {
        reject(new Error(ev.data?.error ?? "Could not decode PGS subtitles."));
      }
    };

    activeWorker.onerror = () => {
      cleanup();
      // Fall back to direct decode if the TV runtime restricts Blob workers.
      resolve(decodePgsBinary(bytes));
    };

    const copy = bytes.slice();
    activeWorker.postMessage(copy.buffer, [copy.buffer]);
  });
}

export function renderPgsCue(canvas: HTMLCanvasElement, cue: PgsBitmapCue | null): void {
  const ctx = canvas.getContext("2d");
  if (!ctx) return;

  if (!cue) {
    if (canvas.width > 0 && canvas.height > 0) {
      ctx.clearRect(0, 0, canvas.width, canvas.height);
    }
    return;
  }

  const srcWidth = cue.videoWidth > 0 ? cue.videoWidth : MAX_CANVAS_WIDTH;
  const srcHeight = cue.videoHeight > 0 ? cue.videoHeight : MAX_CANVAS_HEIGHT;
  const scale = Math.min(1, MAX_CANVAS_WIDTH / srcWidth, MAX_CANVAS_HEIGHT / srcHeight);
  const targetWidth = Math.max(1, Math.round(srcWidth * scale));
  const targetHeight = Math.max(1, Math.round(srcHeight * scale));

  if (canvas.width !== targetWidth || canvas.height !== targetHeight) {
    canvas.width = targetWidth;
    canvas.height = targetHeight;
  }
  ctx.clearRect(0, 0, canvas.width, canvas.height);

  for (const obj of cue.objects) {
    if (obj.width <= 0 || obj.height <= 0) continue;

    // Composite via an offscreen canvas so alpha blending and 4K->1080p scaling work cleanly.
    const offscreen = typeof document !== "undefined" ? document.createElement("canvas") : null;
    const offCtx = offscreen?.getContext("2d") ?? null;
    if (offscreen && offCtx) {
      offscreen.width = obj.width;
      offscreen.height = obj.height;
      const imgData = offCtx.createImageData(obj.width, obj.height);
      imgData.data.set(obj.rgba);
      offCtx.putImageData(imgData, 0, 0);
      ctx.drawImage(
        offscreen,
        Math.round(obj.x * scale),
        Math.round(obj.y * scale),
        Math.max(1, Math.round(obj.width * scale)),
        Math.max(1, Math.round(obj.height * scale)),
      );
    } else {
      const imgData = ctx.createImageData(obj.width, obj.height);
      imgData.data.set(obj.rgba);
      ctx.putImageData(imgData, Math.round(obj.x * scale), Math.round(obj.y * scale));
    }
  }
}

// ---------------------------------------------------------------------------
// SubtitleController
// ---------------------------------------------------------------------------

export function isPgsCodec(codec: string): boolean {
  const c = codec.trim().toLowerCase();
  return c === "pgs" || c === "pgssub" || c === "sup" || c === "hdmv_pgs_subtitle";
}

export function isVttCodec(codec: string): boolean {
  const c = codec.trim().toLowerCase();
  return c === "vtt" || c === "webvtt";
}

export function isSrtCodec(codec: string): boolean {
  const c = codec.trim().toLowerCase();
  return c === "srt" || c === "subrip";
}

export class SubtitleController {
  private readonly fetchFn: FetchLike;

  private textCues: SubtitleCue[] = [];
  private pgsCues: PgsBitmapCue[] = [];
  private activeAbort: AbortController | null = null;
  private lastRenderedPgsCue: PgsBitmapCue | null | undefined = undefined;
  private loadGeneration = 0;

  constructor(options: { fetchFn?: FetchLike } = {}) {
    this.fetchFn = options.fetchFn ?? ((input, init) => globalThis.fetch(input, init));
  }

  clear(): void {
    this.loadGeneration += 1;
    if (this.activeAbort) {
      this.activeAbort.abort();
      this.activeAbort = null;
    }
    this.textCues = [];
    this.pgsCues = [];
    this.lastRenderedPgsCue = undefined;
  }

  destroy(): void {
    this.clear();
  }

  hasPgsCues(): boolean {
    return this.pgsCues.length > 0;
  }

  async loadExternal(subtitle: Pick<ExternalSubtitle, "uri" | "codec">): Promise<void> {
    this.clear();
    const generation = ++this.loadGeneration;
    const controller = new AbortController();
    this.activeAbort = controller;

    try {
      const codec = subtitle.codec.trim().toLowerCase();
      if (!isPgsCodec(codec) && !isVttCodec(codec) && !isSrtCodec(codec)) {
        throw new Error(`Subtitle format "${codec || "unknown"}" is not supported for client-side rendering.`);
      }

      const res = await this.fetchFn(subtitle.uri, {
        method: "GET",
        redirect: "manual",
        signal: controller.signal,
      });

      if (generation !== this.loadGeneration) return;

      if (res.type === "opaqueredirect" || (res.status >= 300 && res.status <= 399)) {
        throw new Error("Subtitle server redirected the request, which is not followed.");
      }
      if (res.status < 200 || res.status > 299) {
        throw new Error(`Subtitle request failed with status ${res.status}.`);
      }

      if (isPgsCodec(codec)) {
        const buffer = await res.arrayBuffer();
        if (generation !== this.loadGeneration) return;
        const decoded = await decodePgsOffThread(new Uint8Array(buffer), controller.signal);
        if (generation !== this.loadGeneration) return;
        this.pgsCues = decoded;
        this.textCues = [];
        this.lastRenderedPgsCue = undefined;
      } else {
        const body = await res.text();
        if (generation !== this.loadGeneration) return;
        if (isVttCodec(codec) || /^\uFEFF?\s*WEBVTT/i.test(body)) {
          this.textCues = parseWebVtt(body);
        } else {
          this.textCues = parseSrt(body);
        }
        this.pgsCues = [];
        this.lastRenderedPgsCue = undefined;
      }
    } catch (err) {
      if (isAbortError(err) || generation !== this.loadGeneration) {
        return;
      }
      const message = err instanceof Error ? err.message : "Could not load subtitle track.";
      throw new Error(redactStreamUrls(message));
    } finally {
      if (this.activeAbort === controller) {
        this.activeAbort = null;
      }
    }
  }

  getActiveTextCue(positionSeconds: number): SubtitleCue | null {
    if (this.textCues.length === 0 || !Number.isFinite(positionSeconds)) return null;
    const active: SubtitleCue[] = [];
    for (const cue of this.textCues) {
      if (cue.startSeconds > positionSeconds) break;
      if (positionSeconds >= cue.startSeconds && positionSeconds < cue.endSeconds) {
        active.push(cue);
      }
    }
    if (active.length === 0) return null;
    const first = active[0];
    if (!first) return null;
    if (active.length === 1) return first;
    return {
      startSeconds: first.startSeconds,
      endSeconds: first.endSeconds,
      text: active.map((c) => c.text).join("\n"),
      alignment: first.alignment,
      style: first.style,
    };
  }

  getActiveText(positionSeconds: number): string | null {
    return this.getActiveTextCue(positionSeconds)?.text ?? null;
  }

  getActivePgsCue(positionSeconds: number): PgsBitmapCue | null {
    if (this.pgsCues.length === 0 || !Number.isFinite(positionSeconds)) return null;
    let matched: PgsBitmapCue | null = null;
    for (const cue of this.pgsCues) {
      if (cue.startSeconds > positionSeconds) break;
      if (positionSeconds >= cue.startSeconds && positionSeconds < cue.endSeconds) {
        matched = cue;
      }
    }
    return matched;
  }

  renderCanvas(canvas: HTMLCanvasElement, positionSeconds: number): void {
    const activeCue = this.getActivePgsCue(positionSeconds);
    if (activeCue === this.lastRenderedPgsCue) {
      return;
    }
    this.lastRenderedPgsCue = activeCue;
    renderPgsCue(canvas, activeCue);
  }
}
