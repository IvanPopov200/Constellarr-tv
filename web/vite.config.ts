import path from "node:path";
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

type TargetPlatform = "browser" | "webos" | "tizen";

function resolvePlatform(raw: string | undefined): TargetPlatform {
  if (raw === "webos" || raw === "tizen") return raw;
  return "browser";
}

/**
 * Packaged Tizen (.wgt) and LG webOS (.ipk) apps load from file:// where Chromium blocks
 * <script type="module"> with CORS errors. In production TV builds we emit a classic IIFE
 * bundle and inject platform runtime scripts cleanly.
 */
function tvPackagedHtmlPlugin(platform: TargetPlatform): Plugin {
  return {
    name: "constellarr-tv-packaged-html",
    apply: "build",
    transformIndexHtml(html) {
      let transformed = html
        .replace(/<script\s+type="module"\s+crossorigin\s+src="([^"]+)"><\/script>/g, '<script defer src="$1"></script>')
        .replace(/<script\s+type="module"\s+src="([^"]+)"><\/script>/g, '<script defer src="$1"></script>')
        .replace(/\s+crossorigin(?=[>\s])/g, "");

      if (platform === "tizen") {
        transformed = transformed.replace(
          "</head>",
          '    <script src="$WEBAPIS/webapis/webapis.js"></script>\n  </head>',
        );
      }
      return transformed;
    },
  };
}

export default defineConfig(({ mode }) => {
  const platform = resolvePlatform(process.env.VITE_PLATFORM);
  const storeEdition = process.env.VITE_STORE_EDITION === "true";
  const appVersion = process.env.VITE_APP_VERSION || process.env.npm_package_version || "0.1.0";
  const isProdBuild = mode === "production";

  return {
    base: "./",
    resolve: {
      alias: {
        "@flavor-routes": path.resolve(
          __dirname,
          storeEdition ? "src/navigation/StoreEmptyRoutes.tsx" : "src/navigation/FullFlavorRoutes.tsx",
        ),
      },
    },
    plugins: [react(), tvPackagedHtmlPlugin(platform)],
    define: {
      __CONSTELLARR_PLATFORM__: JSON.stringify(platform),
      __CONSTELLARR_STORE_EDITION__: JSON.stringify(storeEdition),
      __CONSTELLARR_APP_VERSION__: JSON.stringify(appVersion),
      "FLAVOR.storeEdition": JSON.stringify(storeEdition),
      "FLAVOR.features.explore": JSON.stringify(!storeEdition),
      "FLAVOR.features.requests": JSON.stringify(!storeEdition),
      "FLAVOR.features.downloads": JSON.stringify(!storeEdition),
    },
    build: {
      // Chromium 68 covers webOS 5 (2020) and Tizen 5.5/6.0+ cleanly while staying lean.
      target: "chrome68",
      cssTarget: "chrome68",
      sourcemap: false,
      assetsInlineLimit: 4096,
      chunkSizeWarningLimit: 1200,
      rollupOptions: isProdBuild
        ? {
            output: {
              format: "iife",
              inlineDynamicImports: true,
              entryFileNames: "assets/app.js",
              assetFileNames: "assets/[name][extname]",
            },
          }
        : undefined,
    },
  };
});
