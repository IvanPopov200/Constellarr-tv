import { act, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createBrowserPlatform } from "../platform/browser";
import { pickNextFocusable, TvFocusProvider, useBackHandler } from "./focus";
import { TvButton, TvConfirmDialog } from "./TvPrimitives";

interface RectSpec {
  left: number;
  top: number;
  width: number;
  height: number;
}

function makeDomRect(spec: RectSpec): DOMRect {
  return {
    x: spec.left,
    y: spec.top,
    left: spec.left,
    top: spec.top,
    width: spec.width,
    height: spec.height,
    right: spec.left + spec.width,
    bottom: spec.top + spec.height,
    toJSON: () => ({}),
  };
}

function mockElementRect(el: HTMLElement, spec: RectSpec): void {
  vi.spyOn(el, "getBoundingClientRect").mockReturnValue(makeDomRect(spec));
}

function makeFocusableButton(label: string, spec: RectSpec): HTMLButtonElement {
  const el = document.createElement("button");
  el.textContent = label;
  el.setAttribute("data-focusable", "true");
  mockElementRect(el, spec);
  return el;
}

describe("pickNextFocusable", () => {
  it("navigates Right, Left, Down, and Up across a 2D grid", () => {
    const a1 = makeFocusableButton("a1", { left: 0, top: 0, width: 100, height: 60 });
    const a2 = makeFocusableButton("a2", { left: 140, top: 0, width: 100, height: 60 });
    const a3 = makeFocusableButton("a3", { left: 280, top: 0, width: 100, height: 60 });
    const b1 = makeFocusableButton("b1", { left: 0, top: 100, width: 100, height: 60 });
    const b2 = makeFocusableButton("b2", { left: 140, top: 100, width: 100, height: 60 });
    const b3 = makeFocusableButton("b3", { left: 280, top: 100, width: 100, height: 60 });
    const all = [a1, a2, a3, b1, b2, b3];

    expect(pickNextFocusable(a1, all, "Right")).toBe(a2);
    expect(pickNextFocusable(a2, all, "Right")).toBe(a3);
    expect(pickNextFocusable(a3, all, "Right")).toBeNull();

    expect(pickNextFocusable(a3, all, "Left")).toBe(a2);
    expect(pickNextFocusable(a2, all, "Left")).toBe(a1);
    expect(pickNextFocusable(a1, all, "Left")).toBeNull();

    expect(pickNextFocusable(a2, all, "Down")).toBe(b2);
    expect(pickNextFocusable(b2, all, "Down")).toBeNull();

    expect(pickNextFocusable(b2, all, "Up")).toBe(a2);
    expect(pickNextFocusable(a2, all, "Up")).toBeNull();
  });

  it("prefers orthogonally aligned targets over closer diagonally offset targets", () => {
    const current = makeFocusableButton("current", { left: 200, top: 0, width: 100, height: 50 });
    const diagonalCloser = makeFocusableButton("diagonal", {
      left: 360,
      top: 75,
      width: 100,
      height: 50,
    });
    const alignedBelow = makeFocusableButton("aligned", {
      left: 200,
      top: 150,
      width: 100,
      height: 50,
    });

    expect(pickNextFocusable(current, [current, diagonalCloser, alignedBelow], "Down")).toBe(
      alignedBelow,
    );
  });

  it("prefers horizontally aligned row neighbors over diagonally closer items", () => {
    const current = makeFocusableButton("current", { left: 0, top: 200, width: 100, height: 50 });
    const diagonalRight = makeFocusableButton("diagRight", {
      left: 120,
      top: 320,
      width: 100,
      height: 50,
    });
    const sameRowRight = makeFocusableButton("sameRow", {
      left: 220,
      top: 200,
      width: 100,
      height: 50,
    });

    expect(pickNextFocusable(current, [current, diagonalRight, sameRowRight], "Right")).toBe(
      sameRowRight,
    );
  });

  it("ignores candidates behind the travel axis and never returns current", () => {
    const current = makeFocusableButton("current", { left: 100, top: 100, width: 100, height: 50 });
    const overlappingBehind = makeFocusableButton("behind", {
      left: 30,
      top: 100,
      width: 100,
      height: 50,
    });

    expect(pickNextFocusable(current, [current, overlappingBehind], "Right")).toBeNull();
  });
});

describe("TvConfirmDialog focus trap and Back key dismissal", () => {
  let container: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    (globalThis as unknown as { IS_REACT_ACT_ENVIRONMENT: boolean }).IS_REACT_ACT_ENVIRONMENT =
      true;
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => {
      root.unmount();
    });
    container.remove();
    vi.restoreAllMocks();
  });

  function installDynamicGeometryMock() {
    vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (
      this: HTMLElement,
    ) {
      if (this.getAttribute("data-focus-trap") === "true") {
        return makeDomRect({ left: 400, top: 300, width: 800, height: 320 });
      }
      const text = this.textContent?.trim();
      if (text === "Background Left") {
        return makeDomRect({ left: 40, top: 460, width: 180, height: 60 });
      }
      if (text === "Background Right") {
        return makeDomRect({ left: 1320, top: 460, width: 180, height: 60 });
      }
      if (text === "Background Trigger") {
        return makeDomRect({ left: 720, top: 40, width: 220, height: 60 });
      }
      if (text === "Background Below") {
        return makeDomRect({ left: 720, top: 760, width: 220, height: 60 });
      }
      if (text === "Cancel") {
        return makeDomRect({ left: 680, top: 460, width: 160, height: 60 });
      }
      if (text === "Delete") {
        return makeDomRect({ left: 880, top: 460, width: 160, height: 60 });
      }
      return makeDomRect({ left: 0, top: 0, width: 0, height: 0 });
    });
  }

  it("auto-focuses Cancel inside the focus trap, prevents escape on all 4 axes, dismisses on Back, and restores focus", () => {
    const platform = createBrowserPlatform();
    const onConfirm = vi.fn();
    const onBackgroundBack = vi.fn(() => true);

    installDynamicGeometryMock();
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      cb(0);
      return 1;
    });
    vi.spyOn(window, "cancelAnimationFrame").mockImplementation(() => undefined);

    function Harness() {
      const [open, setOpen] = useState(false);
      useBackHandler(onBackgroundBack, true);

      return (
        <div>
          <TvButton label="Background Left" onClick={() => undefined} />
          <TvButton label="Background Trigger" onClick={() => setOpen(true)} />
          <TvButton label="Background Right" onClick={() => undefined} />
          <TvButton label="Background Below" onClick={() => undefined} />
          <TvConfirmDialog
            open={open}
            title="Confirm action"
            message="Are you sure you want to proceed?"
            confirmLabel="Delete"
            cancelLabel="Cancel"
            destructive
            onConfirm={() => {
              onConfirm();
              setOpen(false);
            }}
            onCancel={() => setOpen(false)}
          />
        </div>
      );
    }

    act(() => {
      root.render(
        <TvFocusProvider platform={platform}>
          <Harness />
        </TvFocusProvider>,
      );
    });

    const triggerBtn = Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
      (b) => b.textContent?.trim() === "Background Trigger",
    )!;
    act(() => {
      triggerBtn.focus();
    });
    expect(document.activeElement).toBe(triggerBtn);

    // Opening the dialog immediately moves focus to Cancel (data-focus-default="true") inside trap.
    act(() => {
      triggerBtn.click();
    });

    const cancelBtn = Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
      (b) => b.textContent?.trim() === "Cancel",
    )!;
    const confirmBtn = Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
      (b) => b.textContent?.trim() === "Delete",
    )!;

    expect(document.activeElement).toBe(cancelBtn);

    // Pressing Left, Up, or Down must NOT escape to background buttons surrounding the dialog.
    for (const key of ["ArrowLeft", "ArrowUp", "ArrowDown"]) {
      act(() => {
        window.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true }));
      });
      expect(document.activeElement).toBe(cancelBtn);
    }

    // Pressing Right moves focus to Delete inside the dialog; another Right cannot escape to Background Right.
    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowRight", bubbles: true }));
    });
    expect(document.activeElement).toBe(confirmBtn);

    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowRight", bubbles: true }));
    });
    expect(document.activeElement).toBe(confirmBtn);

    // Pressing Left moves focus back to Cancel inside the dialog.
    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowLeft", bubbles: true }));
    });
    expect(document.activeElement).toBe(cancelBtn);

    // Pressing Back (Escape) dismisses the dialog without invoking background Back handler and restores focus.
    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
    });

    expect(container.querySelector('[role="dialog"]')).toBeNull();
    expect(onBackgroundBack).not.toHaveBeenCalled();
    expect(onConfirm).not.toHaveBeenCalled();
    expect(document.activeElement).toBe(triggerBtn);
  });

  it("invokes onConfirm when Enter (Select) is pressed on the confirm button", () => {
    const platform = createBrowserPlatform();
    const onConfirm = vi.fn();
    const onCancel = vi.fn();

    installDynamicGeometryMock();
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      cb(0);
      return 1;
    });
    vi.spyOn(window, "cancelAnimationFrame").mockImplementation(() => undefined);

    act(() => {
      root.render(
        <TvFocusProvider platform={platform}>
          <TvConfirmDialog
            open
            title="Proceed?"
            message="This starts a download."
            confirmLabel="Delete"
            cancelLabel="Cancel"
            onConfirm={onConfirm}
            onCancel={onCancel}
          />
        </TvFocusProvider>,
      );
    });

    const cancelBtn = Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
      (b) => b.textContent?.trim() === "Cancel",
    )!;
    const confirmBtn = Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
      (b) => b.textContent?.trim() === "Delete",
    )!;

    expect(document.activeElement).toBe(cancelBtn);

    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowRight", bubbles: true }));
    });
    expect(document.activeElement).toBe(confirmBtn);

    act(() => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    });
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onCancel).not.toHaveBeenCalled();
  });
});
