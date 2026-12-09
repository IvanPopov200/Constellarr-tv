import { mapCommonKey } from "./browser";
import type { PlatformAdapter, TvKey } from "./types";

interface WebOsGlobal {
  platformBack?: () => void;
  deviceInfo?: (cb: (info: { modelName?: string }) => void) => void;
}

interface PalmSystemGlobal {
  platformBack?: () => void;
}

interface WebOsWindow extends Window {
  webOS?: WebOsGlobal;
  PalmSystem?: PalmSystemGlobal;
}

function getWebOsWindow(): WebOsWindow | null {
  return typeof window !== "undefined" ? (window as WebOsWindow) : null;
}

export function createWebOsPlatform(): PlatformAdapter {
  let detectedModel: string | null = null;

  return {
    platform: "webos",

    defaultDeviceName() {
      return detectedModel ? `LG ${detectedModel}` : "LG webOS TV";
    },

    init() {
      const win = getWebOsWindow();
      try {
        win?.webOS?.deviceInfo?.((info) => {
          if (info.modelName && info.modelName.trim()) {
            detectedModel = info.modelName.trim();
          }
        });
      } catch {
        // Ignore when running outside physical webOS hardware.
      }
      return () => undefined;
    },

    mapKeyEvent(event): TvKey {
      // LG webOS physical Back remote key code is 461.
      if (event.keyCode === 461) return "Back";
      return mapCommonKey(event);
    },

    exitApp() {
      const win = getWebOsWindow();
      if (typeof win?.webOS?.platformBack === "function") {
        win.webOS.platformBack();
        return;
      }
      if (typeof win?.PalmSystem?.platformBack === "function") {
        win.PalmSystem.platformBack();
        return;
      }
      win?.close();
    },

    setScreenSaverEnabled() {
      // LG webOS automatically suppresses the screensaver while <video> is playing.
    },

    onCursorVisibilityChange(listener) {
      if (typeof document === "undefined") return () => undefined;
      const handler = (event: Event) => {
        const detail = (event as CustomEvent<{ visibility?: boolean }>).detail;
        if (typeof detail?.visibility === "boolean") {
          listener(detail.visibility);
        }
      };
      document.addEventListener("cursorStateChange", handler);
      return () => document.removeEventListener("cursorStateChange", handler);
    },

    onLifecycleChange(listener) {
      if (typeof document === "undefined") return () => undefined;
      const onVisibility = () => listener(document.visibilityState !== "hidden");
      const onRelaunch = () => listener(true);
      document.addEventListener("visibilitychange", onVisibility);
      document.addEventListener("webOSRelaunch", onRelaunch);
      return () => {
        document.removeEventListener("visibilitychange", onVisibility);
        document.removeEventListener("webOSRelaunch", onRelaunch);
      };
    },
  };
}
