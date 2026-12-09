import { createBrowserPlatform } from "./browser";
import { createTizenPlatform } from "./tizen";
import type { PlatformAdapter, TargetPlatform } from "./types";
import { createWebOsPlatform } from "./webos";

export * from "./types";
export { createBrowserPlatform } from "./browser";
export { createWebOsPlatform } from "./webos";
export { createTizenPlatform } from "./tizen";

export function detectRuntimePlatform(buildTarget: TargetPlatform = __CONSTELLARR_PLATFORM__): TargetPlatform {
  if (buildTarget === "tizen" || buildTarget === "webos") {
    return buildTarget;
  }
  if (typeof window !== "undefined") {
    const w = window as unknown as Record<string, unknown>;
    if (w.tizen || w.webapis) return "tizen";
    if (w.webOS || w.PalmSystem) return "webos";
  }
  return "browser";
}

export function createPlatformAdapter(platform: TargetPlatform = detectRuntimePlatform()): PlatformAdapter {
  if (platform === "tizen") return createTizenPlatform();
  if (platform === "webos") return createWebOsPlatform();
  return createBrowserPlatform();
}
