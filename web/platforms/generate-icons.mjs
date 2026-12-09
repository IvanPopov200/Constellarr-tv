// Pure Node (zlib-only) PNG icon generator for LG webOS and Samsung Tizen packages.
// Renders the exact 6-star Constellarr constellation mark from BrandMark.kt on #0A0A0B.

import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));

const BG = [0x0a, 0x0a, 0x0b];
const FG = [0xf5, 0xf5, 0xf7];

const LINES = [
  [5, 6, 12, 4],
  [12, 4, 18, 8],
  [5, 6, 9, 13],
  [9, 13, 15, 17],
  [15, 17, 18, 8],
  [15, 17, 20, 15],
];

const STARS = [
  [5, 6, 1.4],
  [12, 4, 1.1],
  [18, 8, 1.6],
  [9, 13, 1.2],
  [15, 17, 1.4],
  [20, 15, 1.0],
];

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const typeBuf = Buffer.from(type, "ascii");
  const lenBuf = Buffer.alloc(4);
  lenBuf.writeUInt32BE(data.length, 0);
  const crcInput = Buffer.concat([typeBuf, data]);
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(crcInput), 0);
  return Buffer.concat([lenBuf, typeBuf, data, crcBuf]);
}

function encodeRgbaPng(width, height, rgba) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (stride + 1)] = 0; // filter type: None
    rgba.copy(raw, y * (stride + 1) + 1, y * stride, (y + 1) * stride);
  }
  const compressed = zlib.deflateSync(raw, { level: 9 });

  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;

  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    pngChunk("IHDR", ihdr),
    pngChunk("IDAT", compressed),
    pngChunk("IEND", Buffer.alloc(0)),
  ]);
}

function distToSegment(px, py, x1, y1, x2, y2) {
  const dx = x2 - x1;
  const dy = y2 - y1;
  const lenSq = dx * dx + dy * dy;
  let t = 0;
  if (lenSq > 0) {
    t = Math.max(0, Math.min(1, ((px - x1) * dx + (py - y1) * dy) / lenSq));
  }
  const cx = x1 + t * dx;
  const cy = y1 + t * dy;
  return Math.hypot(px - cx, py - cy);
}

function renderMarkPng(width, height, markScaleRatio, transparentBg = false) {
  const rgba = Buffer.alloc(width * height * 4);
  const markSize = Math.min(width, height) * markScaleRatio;
  const offsetX = (width - markSize) / 2;
  const offsetY = (height - markSize) / 2;
  const scale = markSize / 24;
  const halfStroke = 0.45 * scale;
  const aa = 0.85;

  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let fgAlpha = 0;

      // Subtle radial glow behind constellation on opaque backgrounds.
      let bgR = BG[0];
      let bgG = BG[1];
      let bgB = BG[2];
      if (!transparentBg) {
        const dx = (x - width / 2) / (Math.min(width, height) * 0.65);
        const dy = (y - height / 2) / (Math.min(width, height) * 0.65);
        const dist = Math.hypot(dx, dy);
        const glow = Math.max(0, 1 - dist);
        const lift = Math.round(glow * glow * 14);
        bgR = Math.min(255, BG[0] + lift);
        bgG = Math.min(255, BG[1] + lift);
        bgB = Math.min(255, BG[2] + lift + 2);
      }

      // Constellation connecting strokes at 50% opacity.
      for (const [x1, y1, x2, y2] of LINES) {
        const d = distToSegment(
          x + 0.5,
          y + 0.5,
          offsetX + x1 * scale,
          offsetY + y1 * scale,
          offsetX + x2 * scale,
          offsetY + y2 * scale,
        );
        if (d < halfStroke + aa) {
          const cov = Math.max(0, Math.min(1, (halfStroke + aa - d) / (aa * 2)));
          fgAlpha = Math.max(fgAlpha, cov * 0.5);
        }
      }

      // Six crisp constellation stars at full opacity.
      for (const [sx, sy, sr] of STARS) {
        const radius = sr * scale;
        const d = Math.hypot(x + 0.5 - (offsetX + sx * scale), y + 0.5 - (offsetY + sy * scale));
        if (d < radius + aa) {
          const cov = Math.max(0, Math.min(1, (radius + aa - d) / (aa * 2)));
          fgAlpha = Math.max(fgAlpha, cov);
        }
      }

      const idx = (y * width + x) * 4;
      if (transparentBg) {
        rgba[idx] = FG[0];
        rgba[idx + 1] = FG[1];
        rgba[idx + 2] = FG[2];
        rgba[idx + 3] = Math.round(fgAlpha * 255);
      } else {
        rgba[idx] = Math.round(bgR * (1 - fgAlpha) + FG[0] * fgAlpha);
        rgba[idx + 1] = Math.round(bgG * (1 - fgAlpha) + FG[1] * fgAlpha);
        rgba[idx + 2] = Math.round(bgB * (1 - fgAlpha) + FG[2] * fgAlpha);
        rgba[idx + 3] = 255;
      }
    }
  }

  return encodeRgbaPng(width, height, rgba);
}

function writeAsset(relPath, width, height, markScaleRatio, transparentBg = false) {
  const target = path.join(__dirname, relPath);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  const png = renderMarkPng(width, height, markScaleRatio, transparentBg);
  fs.writeFileSync(target, png);
  console.log(`Generated ${relPath} (${width}x${height}, ${(png.length / 1024).toFixed(1)} KB)`);
}

// LG webOS assets
writeAsset("webos/assets/icon-80.png", 80, 80, 0.72, false);
writeAsset("webos/assets/icon-130.png", 130, 130, 0.72, false);
writeAsset("webos/assets/store-icon-400.png", 400, 400, 0.68, false);
writeAsset("webos/assets/bg-1920x1080.png", 1920, 1080, 0.24, false);

// Samsung Tizen assets (512x423 launcher/background + 1920x1080 foreground PNG <= 300KB)
writeAsset("tizen/assets/icon-512x423.png", 512, 423, 0.62, false);
writeAsset("tizen/assets/store-foreground-1920x1080.png", 1920, 1080, 0.26, true);
