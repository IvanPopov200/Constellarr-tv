// Stages the built Tizen bundle + config.xml + icons and packages a .wgt archive.
// When Tizen CLI is installed and --profile <name> is provided, produces a signed store .wgt;
// otherwise produces an unsigned .wgt for verification or DUID re-signing.

import crypto from "node:crypto";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const webRoot = path.resolve(__dirname, "../..");

function parseArgs(argv) {
  const out = {
    flavor: "store",
    version: null,
    profile: process.env.TIZEN_CERT_PROFILE || null,
    outDir: path.join(webRoot, "build"),
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--flavor" && argv[i + 1]) out.flavor = argv[++i];
    else if (arg === "--version" && argv[i + 1]) out.version = argv[++i];
    else if (arg === "--profile" && argv[i + 1]) out.profile = argv[++i];
    else if (arg === "--out" && argv[i + 1]) out.outDir = path.resolve(argv[++i]);
  }
  return out;
}

function sanitizeTizenVersion(raw) {
  const match = /^v?(\d+\.\d+\.\d+)/.exec((raw || "").trim());
  return match ? match[1] : "0.1.0";
}

function hasBinary(name) {
  try {
    return execFileSync("which", [name], { encoding: "utf8" }).trim().length > 0;
  } catch {
    return false;
  }
}

const args = parseArgs(process.argv.slice(2));
if (args.flavor !== "store" && args.flavor !== "full") {
  console.error(`Unsupported flavor '${args.flavor}'. Use 'store' or 'full'.`);
  process.exit(1);
}

const pkgJson = JSON.parse(fs.readFileSync(path.join(webRoot, "package.json"), "utf8"));
const version = sanitizeTizenVersion(args.version || process.env.VITE_APP_VERSION || pkgJson.version);

const distDir = path.join(webRoot, "dist", `tizen-${args.flavor}`);
if (!fs.existsSync(path.join(distDir, "index.html"))) {
  console.error(`Build output missing at ${distDir}. Run npm run build:tizen:${args.flavor} first.`);
  process.exit(1);
}

const stageDir = path.join(args.outDir, `tizen-${args.flavor}-stage`);
fs.rmSync(stageDir, { recursive: true, force: true });
fs.mkdirSync(stageDir, { recursive: true });

// Copy compiled web bundle
fs.cpSync(distDir, stageDir, { recursive: true });

// Copy Tizen launcher icon
const assetsOut = path.join(stageDir, "assets");
fs.mkdirSync(assetsOut, { recursive: true });
fs.copyFileSync(
  path.join(__dirname, "assets", "icon-512x423.png"),
  path.join(assetsOut, "icon-512x423.png"),
);

// Stamp version into config.xml and sanity-check required public-store elements.
let configXml = fs.readFileSync(path.join(__dirname, "config.xml"), "utf8");
// The XML declaration has its own version. Only stamp the widget's version.
const widgetVersion = /(<widget\b[^>]*?\s)version="[^"]+"/;
if (!widgetVersion.test(configXml)) {
  throw new Error("Invalid Tizen config.xml: missing widget version.");
}
configXml = configXml.replace(widgetVersion, `$1version="${version}"`);
if (!configXml.includes("<tizen:profile name=\"tv-samsung\"/>")) {
  console.error("Invalid Tizen config.xml: missing tv-samsung profile.");
  process.exit(1);
}
fs.writeFileSync(path.join(stageDir, "config.xml"), configXml);

const wgtOutDir = path.join(args.outDir, "tizen");
fs.mkdirSync(wgtOutDir, { recursive: true });

let finalPath;
if (args.profile && hasBinary("tizen")) {
  execFileSync(
    "tizen",
    ["package", "-t", "wgt", "-s", args.profile, "-o", wgtOutDir, "--", stageDir],
    { stdio: "inherit" },
  );
  const generated = fs
    .readdirSync(wgtOutDir)
    .filter((f) => f.endsWith(".wgt") && !f.startsWith("constellarr-tv-"))
    .sort()[0];
  if (!generated) {
    console.error("tizen package did not produce a .wgt archive.");
    process.exit(1);
  }
  finalPath = path.join(wgtOutDir, `constellarr-tv-${version}-tizen-${args.flavor}.wgt`);
  fs.renameSync(path.join(wgtOutDir, generated), finalPath);
} else {
  finalPath = path.join(wgtOutDir, `constellarr-tv-${version}-tizen-${args.flavor}-unsigned.wgt`);
  fs.rmSync(finalPath, { force: true });
  if (hasBinary("zip")) {
    execFileSync("zip", ["-rq", finalPath, "."], { cwd: stageDir, stdio: "inherit" });
  } else if (hasBinary("python3")) {
    execFileSync(
      "python3",
      [
        "-c",
        "import os, sys, zipfile\n" +
          "root, out = sys.argv[1], sys.argv[2]\n" +
          "with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as zf:\n" +
          "  for base, _, files in os.walk(root):\n" +
          "    for name in sorted(files):\n" +
          "      full = os.path.join(base, name)\n" +
          "      zf.write(full, os.path.relpath(full, root))\n",
        stageDir,
        finalPath,
      ],
      { stdio: "inherit" },
    );
  } else {
    console.error("Neither 'tizen', 'zip', nor 'python3' was found to build the .wgt archive.");
    process.exit(1);
  }
}

const wgtBytes = fs.readFileSync(finalPath);
const sha256 = crypto.createHash("sha256").update(wgtBytes).digest("hex");
console.log(`Packaged ${finalPath} (${(wgtBytes.length / 1024).toFixed(1)} KB, sha256=${sha256})`);
