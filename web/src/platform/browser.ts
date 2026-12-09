import type { PlatformAdapter, TvKey } from "./types";

export function mapCommonKey(event: Pick<KeyboardEvent, "key" | "code" | "keyCode">): TvKey {
  switch (event.key) {
    case "ArrowUp":
    case "Up":
      return "Up";
    case "ArrowDown":
    case "Down":
      return "Down";
    case "ArrowLeft":
    case "Left":
      return "Left";
    case "ArrowRight":
    case "Right":
      return "Right";
    case "Enter":
      return "Select";
    case "Escape":
    case "Backspace":
    case "GoBack":
    case "BrowserBack":
      return "Back";
    case "MediaPlay":
      return "Play";
    case "MediaPause":
      return "Pause";
    case "MediaPlayPause":
      return "PlayPause";
    case "MediaStop":
      return "Stop";
    case "MediaFastForward":
      return "FastForward";
    case "MediaRewind":
      return "Rewind";
    default:
      break;
  }

  switch (event.keyCode) {
    case 38:
      return "Up";
    case 40:
      return "Down";
    case 37:
      return "Left";
    case 39:
      return "Right";
    case 13:
      return "Select";
    case 27:
    case 8:
      return "Back";
    case 415:
      return "Play";
    case 19:
      return "Pause";
    case 413:
      return "Stop";
    case 412:
      return "Rewind";
    case 417:
      return "FastForward";
    case 403:
      return "Red";
    case 404:
      return "Green";
    case 405:
      return "Yellow";
    case 406:
      return "Blue";
    default:
      return "Unknown";
  }
}

export function createBrowserPlatform(): PlatformAdapter {
  return {
    platform: "browser",
    defaultDeviceName: () => "Constellarr Web TV",
    init: () => () => undefined,
    mapKeyEvent: mapCommonKey,
    exitApp: () => undefined,
    setScreenSaverEnabled: () => undefined,
    onCursorVisibilityChange: () => () => undefined,
    onLifecycleChange(listener) {
      if (typeof document === "undefined") return () => undefined;
      const onChange = () => listener(document.visibilityState !== "hidden");
      document.addEventListener("visibilitychange", onChange);
      return () => document.removeEventListener("visibilitychange", onChange);
    },
  };
}
