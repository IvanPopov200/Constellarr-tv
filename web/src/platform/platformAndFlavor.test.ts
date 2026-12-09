import { afterEach, describe, expect, it, vi } from "vitest";
import { createFlavorConfig } from "../config/flavor";
import { createBrowserPlatform, createTizenPlatform, createWebOsPlatform } from "./index";

afterEach(() => {
  const w = window as unknown as Record<string, unknown>;
  delete w.tizen;
  delete w.webapis;
  delete w.webOS;
  delete w.PalmSystem;
});

describe("PlatformAdapter seam and dual-flavor config", () => {
  it("disables explore, requests, and downloads in store builds and enables them in full builds", () => {
    const store = createFlavorConfig("webos", true, "1.0.0");
    expect(store.features).toEqual({ explore: false, requests: false, downloads: false });

    const full = createFlavorConfig("tizen", false, "1.0.0");
    expect(full.features).toEqual({ explore: true, requests: true, downloads: true });
  });

  it("maps LG webOS remote keys, cursor visibility events, and platformBack exit", () => {
    const platformBack = vi.fn();
    (window as unknown as Record<string, unknown>).webOS = { platformBack };

    const adapter = createWebOsPlatform();
    expect(adapter.mapKeyEvent({ key: "", code: "", keyCode: 461 })).toBe("Back");
    expect(adapter.mapKeyEvent({ key: "", code: "", keyCode: 415 })).toBe("Play");

    const onCursor = vi.fn();
    const unsub = adapter.onCursorVisibilityChange(onCursor);
    document.dispatchEvent(new CustomEvent("cursorStateChange", { detail: { visibility: true } }));
    expect(onCursor).toHaveBeenCalledWith(true);
    unsub();

    adapter.exitApp();
    expect(platformBack).toHaveBeenCalledTimes(1);
  });

  it("registers Tizen media keys, maps Return/PlayPause, toggles screensaver, and exits cleanly", () => {
    const registerKeyBatch = vi.fn();
    const unregisterKeyBatch = vi.fn();
    const exit = vi.fn();
    const setScreenSaver = vi.fn();

    (window as unknown as Record<string, unknown>).tizen = {
      tvinputdevice: { registerKeyBatch, unregisterKeyBatch },
      application: { getCurrentApplication: () => ({ exit }) },
    };
    (window as unknown as Record<string, unknown>).webapis = {
      appcommon: {
        AppCommonScreenSaverState: { SCREEN_SAVER_OFF: 0, SCREEN_SAVER_ON: 1 },
        setScreenSaver,
      },
      productinfo: { getRealModel: () => "QN90D" },
    };

    const adapter = createTizenPlatform();
    expect(adapter.defaultDeviceName()).toBe("Samsung QN90D");
    const teardown = adapter.init();
    expect(registerKeyBatch).toHaveBeenCalledTimes(1);

    expect(adapter.mapKeyEvent({ key: "", code: "", keyCode: 10009 })).toBe("Back");
    expect(adapter.mapKeyEvent({ key: "", code: "", keyCode: 10252 })).toBe("PlayPause");

    adapter.setScreenSaverEnabled(false);
    expect(setScreenSaver).toHaveBeenCalledWith(0);

    adapter.exitApp();
    expect(exit).toHaveBeenCalledTimes(1);

    teardown();
    expect(unregisterKeyBatch).toHaveBeenCalledTimes(1);
  });

  it("maps standard browser keyboard navigation for desktop dev", () => {
    const adapter = createBrowserPlatform();
    expect(adapter.mapKeyEvent({ key: "ArrowRight", code: "ArrowRight", keyCode: 39 })).toBe("Right");
    expect(adapter.mapKeyEvent({ key: "Enter", code: "Enter", keyCode: 13 })).toBe("Select");
    expect(adapter.mapKeyEvent({ key: "Escape", code: "Escape", keyCode: 27 })).toBe("Back");
  });
});
