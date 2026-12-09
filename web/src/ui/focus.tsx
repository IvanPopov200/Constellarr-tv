// Deterministic 10-foot LRUD spatial navigation engine + LG Magic Remote pointer sync.
// Handles D-pad Up/Down/Left/Right/Select/Back, modal focus traps, per-group focus memory,
// and pointer hover synchronization without external dependencies.

import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import type { PlatformAdapter, TvKey } from "../platform/types";

type Direction = "Up" | "Down" | "Left" | "Right";

interface FocusContextValue {
  platform: PlatformAdapter;
  cursorVisible: boolean;
  focusElement: (el: HTMLElement | null) => boolean;
  focusFirstInScope: (scope?: HTMLElement | null) => boolean;
  moveFocus: (direction: Direction) => boolean;
  registerBackHandler: (handler: () => boolean) => () => void;
  registerMediaKeyHandler: (handler: (key: TvKey) => boolean) => () => void;
}

const FocusContext = createContext<FocusContextValue | null>(null);

function isEditableInput(el: Element | null): boolean {
  if (!el) return false;
  const tag = el.tagName.toLowerCase();
  return tag === "input" || tag === "textarea" || tag === "select";
}

function isElementVisible(el: HTMLElement): boolean {
  if (el.hasAttribute("disabled") || el.getAttribute("aria-disabled") === "true") return false;
  const style = window.getComputedStyle(el);
  if (style.display === "none" || style.visibility === "hidden") return false;
  const rect = el.getBoundingClientRect();
  return rect.width > 0 && rect.height > 0;
}

function getActiveScope(): HTMLElement {
  const traps = Array.from(document.querySelectorAll<HTMLElement>('[data-focus-trap="true"]'));
  for (let i = traps.length - 1; i >= 0; i--) {
    const trap = traps[i];
    if (trap && isElementVisible(trap)) return trap;
  }
  return document.body;
}

function getFocusables(scope: HTMLElement): HTMLElement[] {
  const nodes = Array.from(scope.querySelectorAll<HTMLElement>('[data-focusable="true"]'));
  return nodes.filter(isElementVisible);
}

export function pickNextFocusable(
  current: HTMLElement,
  candidates: HTMLElement[],
  direction: Direction,
): HTMLElement | null {
  const src = current.getBoundingClientRect();
  const srcCx = src.left + src.width / 2;
  const srcCy = src.top + src.height / 2;

  let best: HTMLElement | null = null;
  let bestScore = Number.POSITIVE_INFINITY;

  for (const cand of candidates) {
    if (cand === current) continue;
    const dst = cand.getBoundingClientRect();
    const dstCx = dst.left + dst.width / 2;
    const dstCy = dst.top + dst.height / 2;

    let primary = 0;
    let secondary = 0;
    let overlapsOrtho = false;

    if (direction === "Right") {
      primary = dst.left - src.right;
      if (dstCx <= srcCx + 1) continue;
      if (primary < -src.width * 0.4) continue;
      primary = Math.max(0, primary);
      secondary = Math.abs(dstCy - srcCy);
      overlapsOrtho = dst.bottom > src.top && dst.top < src.bottom;
    } else if (direction === "Left") {
      primary = src.left - dst.right;
      if (dstCx >= srcCx - 1) continue;
      if (primary < -src.width * 0.4) continue;
      primary = Math.max(0, primary);
      secondary = Math.abs(dstCy - srcCy);
      overlapsOrtho = dst.bottom > src.top && dst.top < src.bottom;
    } else if (direction === "Down") {
      primary = dst.top - src.bottom;
      if (dstCy <= srcCy + 1) continue;
      if (primary < -src.height * 0.4) continue;
      primary = Math.max(0, primary);
      secondary = Math.abs(dstCx - srcCx);
      overlapsOrtho = dst.right > src.left && dst.left < src.right;
    } else {
      primary = src.top - dst.bottom;
      if (dstCy >= srcCy - 1) continue;
      if (primary < -src.height * 0.4) continue;
      primary = Math.max(0, primary);
      secondary = Math.abs(dstCx - srcCx);
      overlapsOrtho = dst.right > src.left && dst.left < src.right;
    }

    // Prefer elements aligned on the orthogonal axis (same row/column) and closest along travel axis.
    const orthoWeight = overlapsOrtho ? 1.2 : 3.5;
    const score = primary * 1.0 + secondary * orthoWeight;
    if (score < bestScore) {
      bestScore = score;
      best = cand;
    }
  }

  return best;
}

function scrollIntoViewSafely(el: HTMLElement): void {
  try {
    el.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "auto" });
  } catch {
    try {
      el.scrollIntoView(false);
    } catch {
      // Ignore in headless/jsdom environments.
    }
  }
}

export function TvFocusProvider({
  platform,
  children,
}: {
  platform: PlatformAdapter;
  children: ReactNode;
}) {
  const [cursorVisible, setCursorVisible] = useState(false);
  const backHandlersRef = useRef<Array<() => boolean>>([]);
  const mediaHandlersRef = useRef<Array<(key: TvKey) => boolean>>([]);

  useEffect(() => {
    const unsubCursor = platform.onCursorVisibilityChange((visible) => {
      setCursorVisible(visible);
    });
    const onPointerMove = () => setCursorVisible(true);
    window.addEventListener("mousemove", onPointerMove, { passive: true });
    return () => {
      unsubCursor();
      window.removeEventListener("mousemove", onPointerMove);
    };
  }, [platform]);

  const api = useMemo<FocusContextValue>(() => {
    const focusElement = (el: HTMLElement | null): boolean => {
      if (!el || !isElementVisible(el)) return false;
      el.focus({ preventScroll: true });
      scrollIntoViewSafely(el);
      return document.activeElement === el;
    };

    const focusFirstInScope = (scope?: HTMLElement | null): boolean => {
      const targetScope = scope ?? getActiveScope();
      const preferred = targetScope.querySelector<HTMLElement>('[data-focus-default="true"]');
      if (preferred && focusElement(preferred)) return true;
      const all = getFocusables(targetScope);
      return all.length > 0 ? focusElement(all[0] ?? null) : false;
    };

    const moveFocus = (direction: Direction): boolean => {
      const scope = getActiveScope();
      const candidates = getFocusables(scope);
      if (candidates.length === 0) return false;
      const active = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      if (!active || !scope.contains(active) || !candidates.includes(active)) {
        return focusFirstInScope(scope);
      }
      const next = pickNextFocusable(active, candidates, direction);
      if (!next) return false;
      return focusElement(next);
    };

    const registerBackHandler = (handler: () => boolean) => {
      backHandlersRef.current.push(handler);
      return () => {
        const idx = backHandlersRef.current.lastIndexOf(handler);
        if (idx >= 0) backHandlersRef.current.splice(idx, 1);
      };
    };

    const registerMediaKeyHandler = (handler: (key: TvKey) => boolean) => {
      mediaHandlersRef.current.push(handler);
      return () => {
        const idx = mediaHandlersRef.current.lastIndexOf(handler);
        if (idx >= 0) mediaHandlersRef.current.splice(idx, 1);
      };
    };

    return {
      platform,
      cursorVisible,
      focusElement,
      focusFirstInScope,
      moveFocus,
      registerBackHandler,
      registerMediaKeyHandler,
    };
  }, [platform, cursorVisible]);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      const key = platform.mapKeyEvent(event);
      if (key === "Unknown") return;

      const active = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      const inTextInput = isEditableInput(active);

      if (key === "Up" || key === "Down" || key === "Left" || key === "Right") {
        // Inside text inputs, let Left/Right move the caret; Up/Down always escape so remotes never trap.
        if (inTextInput && (key === "Left" || key === "Right")) {
          return;
        }
        event.preventDefault();
        setCursorVisible(false);
        api.moveFocus(key);
        return;
      }

      if (key === "Select") {
        if (inTextInput) return;
        if (active && active.getAttribute("data-focusable") === "true") {
          event.preventDefault();
          active.click();
        }
        return;
      }

      if (key === "Back") {
        // Inside text inputs, Backspace deletes characters; Escape/TV Back always triggers Back.
        if (inTextInput && event.key === "Backspace") {
          return;
        }
        event.preventDefault();
        const handlers = backHandlersRef.current;
        for (let i = handlers.length - 1; i >= 0; i--) {
          if (handlers[i]?.()) return;
        }
        return;
      }

      // Media and color remote keys.
      const mediaHandlers = mediaHandlersRef.current;
      for (let i = mediaHandlers.length - 1; i >= 0; i--) {
        if (mediaHandlers[i]?.(key)) {
          event.preventDefault();
          return;
        }
      }
    };

    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [api, platform]);

  return <FocusContext.Provider value={api}>{children}</FocusContext.Provider>;
}

export function useTvFocus(): FocusContextValue {
  const ctx = useContext(FocusContext);
  if (!ctx) {
    throw new Error("useTvFocus must be used inside TvFocusProvider.");
  }
  return ctx;
}

export function useBackHandler(handler: () => boolean, enabled = true): void {
  const { registerBackHandler } = useTvFocus();
  const handlerRef = useRef(handler);
  handlerRef.current = handler;

  useEffect(() => {
    if (!enabled) return;
    return registerBackHandler(() => handlerRef.current());
  }, [enabled, registerBackHandler]);
}

export function useMediaKeyHandler(handler: (key: TvKey) => boolean, enabled = true): void {
  const { registerMediaKeyHandler } = useTvFocus();
  const handlerRef = useRef(handler);
  handlerRef.current = handler;

  useEffect(() => {
    if (!enabled) return;
    return registerMediaKeyHandler((key) => handlerRef.current(key));
  }, [enabled, registerMediaKeyHandler]);
}

/**
 * Keeps LG Magic Remote pointer hover synchronized with TV keyboard focus.
 */
export function usePointerFocusHandlers(onFocusCb?: () => void) {
  const { cursorVisible, focusElement } = useTvFocus();
  return {
    onMouseEnter: (e: React.MouseEvent<HTMLElement>) => {
      if (cursorVisible) {
        focusElement(e.currentTarget);
      }
    },
    onFocus: () => {
      onFocusCb?.();
    },
  };
}
