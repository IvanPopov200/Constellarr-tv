// Stages the built webOS bundle + appinfo.json + icons and packages an unsigned .ipk
// via @webos-tools/cli (`ares-package`), plus a SHA-256 package manifest.

import crypto from "node:crypto";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const webRoot = path.resolve(__dirname, "../..");

function parseArgs(argv) {
  const out = { flavor: "store", version: null, appId: null, outDir: path.join(webRoot, "build") };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--flavor" && argv[i + 1]) out.flavor = argv[++i];
    else if (arg === "--version" && argv[i + 1]) out.version = argv[++i];
    else if (arg === "--id" && argv[i + 1]) out.appId = argv[++i];
    else if (arg === "--out" && argv[i + 1]) out.outDir = path.resolve(argv[++i]);
  }
  return out;
}

function sanitizeSemver(raw) {
  const match = /^v?(\d+\.\d+\.\d+)/.exec((raw || "").trim());
  return match ? match[1] : "0.1.0";
}

function findAresPackage() {
  try {
    const resolved = execFileSync("which", ["ares-package"], { encoding: "utf8" }).trim();
    if (resolved) return { cmd: resolved, prefixArgs: [] };
  } catch {
    // Fall back to npx @webos-tools/cli
  }
  return { cmd: "npx", prefixArgs: ["--yes", "--package", "@webos-tools/cli", "ares-package"] };
}

const args = parseArgs(process.argv.slice(2));
if (args.flavor !== "store" && args.flavor !== "full") {
  console.error(`Unsupported flavor '${args.flavor}'. Use 'store' or 'full'.`);
  process.exit(1);
}

const pkgJson = JSON.parse(fs.readFileSync(path.join(webRoot, "package.json"), "utf8"));
const version = sanitizeSemver(args.version || process.env.VITE_APP_VERSION || pkgJson.version);

const distDir = path.join(webRoot, "dist", `webos-${args.flavor}`);
if (!fs.existsSync(path.join(distDir, "index.html"))) {
  console.error(`Build output missing at ${distDir}. Run npm run build:webos:${args.flavor} first.`);
  process.exit(1);
}

const stageDir = path.join(args.outDir, `webos-${args.flavor}-stage`);
fs.rmSync(stageDir, { recursive: true, force: true });
fs.mkdirSync(stageDir, { recursive: true });

// Copy compiled web bundle
fs.cpSync(distDir, stageDir, { recursive: true });

// Copy required webOS launcher & background assets (exclude store-only 400x400 upload asset)
const assetsOut = path.join(stageDir, "assets");
fs.mkdirSync(assetsOut, { recursive: true });
for (const filename of ["icon-80.png", "icon-130.png", "bg-1920x1080.png"]) {
  fs.copyFileSync(path.join(__dirname, "assets", filename), path.join(assetsOut, filename));
}

// Stamp appinfo.json
const appinfo = JSON.parse(fs.readFileSync(path.join(__dirname, "appinfo.json"), "utf8"));
appinfo.version = version;
if (args.appId) {
  appinfo.id = args.appId;
}
fs.writeFileSync(path.join(stageDir, "appinfo.json"), `${JSON.stringify(appinfo, null, 2)}\n`);

// Package unsigned .ipk (LG Seller Lounge signs the package during ingestion)
const ipkOutDir = path.join(args.outDir, "webos");
fs.mkdirSync(ipkOutDir, { recursive: true });
const ares = findAresPackage();
execFileSync(ares.cmd, [...ares.prefixArgs, stageDir, "-o", ipkOutDir], { stdio: "inherit" });

const producedName = `${appinfo.id}_${version}_all.ipk`;
const producedPath = path.join(ipkOutDir, producedName);
if (!fs.existsSync(producedPath)) {
  console.error(`Expected IPK not found at ${producedPath}`);
  process.exit(1);
}

const finalName = `constellarr-tv-${version}-webos-${args.flavor}.ipk`;
const finalPath = path.join(ipkOutDir, finalName);
fs.copyFileSync(producedPath, finalPath);

const ipkBytes = fs.readFileSync(finalPath);
const sha256 = crypto.createHash("sha256").update(ipkBytes).digest("hex");

const manifest = {
  id: appinfo.id,
  version,
  type: "web",
  title: appinfo.title,
  appDescription: "Constellarr TV client for LG webOS.",
  sourceUrl: "https://github.com/IvanPopov200/Constellarr-tv",
  rootRequired: false,
  ipkUrl: finalName,
  ipkHash: { sha256 },
  ipkSize: ipkBytes.length,
};
fs.writeFileSync(
  path.join(ipkOutDir, `${appinfo.id}-${args.flavor}.manifest.json`),
  `${JSON.stringify(manifest, null, 2)}\n`,
);

console.log(`Packaged ${finalPath} (${(ipkBytes.length / 1024).toFixed(1)} KB, sha256=${sha256})`);
