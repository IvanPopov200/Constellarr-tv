import { mapCommonKey } from "./browser";
import type { PlatformAdapter, TvKey } from "./types";

interface TizenApp {
  exit(): void;
}

interface TizenGlobal {
  application?: {
    getCurrentApplication?: () => TizenApp;
  };
  tvinputdevice?: {
    registerKeyBatch?: (keys: string[]) => void;
    unregisterKeyBatch?: (keys: string[]) => void;
    registerKey?: (key: string) => void;
    unregisterKey?: (key: string) => void;
  };
}

interface WebApisGlobal {
  appcommon?: {
    AppCommonScreenSaverState?: {
      SCREEN_SAVER_OFF: number;
      SCREEN_SAVER_ON: number;
    };
    setScreenSaver?: (state: number) => void;
  };
  productinfo?: {
    getRealModel?: () => string;
  };
}

interface TizenWindow extends Window {
  tizen?: TizenGlobal;
  webapis?: WebApisGlobal;
}

const TIZEN_REMOTE_KEYS = [
  "MediaPlay",
  "MediaPause",
  "MediaPlayPause",
  "MediaStop",
  "MediaFastForward",
  "MediaRewind",
  "ColorF0Red",
  "ColorF1Green",
  "ColorF2Yellow",
  "ColorF3Blue",
];

function getTizenWindow(): TizenWindow | null {
  return typeof window !== "undefined" ? (window as TizenWindow) : null;
}

export function createTizenPlatform(): PlatformAdapter {
  return {
    platform: "tizen",

    defaultDeviceName() {
      const win = getTizenWindow();
      try {
        const model = win?.webapis?.productinfo?.getRealModel?.();
        if (model && model.trim()) {
          return `Samsung ${model.trim()}`;
        }
      } catch {
        // Ignore outside Tizen hardware.
      }
      return "Samsung Tizen TV";
    },

    init() {
      const win = getTizenWindow();
      const input = win?.tizen?.tvinputdevice;
      try {
        if (typeof input?.registerKeyBatch === "function") {
          input.registerKeyBatch(TIZEN_REMOTE_KEYS);
        } else if (typeof input?.registerKey === "function") {
          for (const key of TIZEN_REMOTE_KEYS) {
            input.registerKey(key);
          }
        }
      } catch {
        // Ignore on emulator/browser environments lacking specific keys.
      }

      return () => {
        try {
          if (typeof input?.unregisterKeyBatch === "function") {
            input.unregisterKeyBatch(TIZEN_REMOTE_KEYS);
          } else if (typeof input?.unregisterKey === "function") {
            for (const key of TIZEN_REMOTE_KEYS) {
              input.unregisterKey(key);
            }
          }
        } catch {
          // Ignore teardown errors.
        }
      };
    },

    mapKeyEvent(event): TvKey {
      // Samsung Tizen remote key codes: 10009 = Return/Back, 10252 = MediaPlayPause.
      if (event.keyCode === 10009) return "Back";
      if (event.keyCode === 10252) return "PlayPause";
      return mapCommonKey(event);
    },

    exitApp() {
      const win = getTizenWindow();
      try {
        win?.tizen?.application?.getCurrentApplication?.().exit();
      } catch {
        // Ignore outside Tizen runtime.
      }
    },

    setScreenSaverEnabled(enabled) {
      const win = getTizenWindow();
      try {
        const appcommon = win?.webapis?.appcommon;
        if (!appcommon?.setScreenSaver || !appcommon.AppCommonScreenSaverState) return;
        const state = enabled
          ? appcommon.AppCommonScreenSaverState.SCREEN_SAVER_ON
          : appcommon.AppCommonScreenSaverState.SCREEN_SAVER_OFF;
        appcommon.setScreenSaver(state);
      } catch {
        // Ignore outside Tizen hardware.
      }
    },

    onCursorVisibilityChange: () => () => undefined,

    onLifecycleChange(listener) {
      if (typeof document === "undefined") return () => undefined;
      const onVisibility = () => listener(document.visibilityState !== "hidden");
      document.addEventListener("visibilitychange", onVisibility);
      return () => document.removeEventListener("visibilitychange", onVisibility);
    },
  };
}
