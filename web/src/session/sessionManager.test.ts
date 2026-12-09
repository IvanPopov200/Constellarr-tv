import { describe, expect, it, vi } from "vitest";
import type { AuthUser } from "../api/auth";
import type { FetchLike } from "../api/client";
import { MemoryCredentialStore } from "./credentialStore";
import { SessionManager } from "./sessionManager";

const SAMPLE_USER: AuthUser = {
  id: "u1",
  name: "Alex",
  active: true,
  roles: ["member"],
  permissions: ["library.read"],
  createdAt: "2026-01-01T00:00:00Z",
  jellyfinId: "jf1",
  hasPassword: true,
};

describe("SessionManager", () => {
  it("loads signedOut when credential store is empty", async () => {
    const store = new MemoryCredentialStore(null);
    const mgr = new SessionManager({
      store,
      eventStreamer: async () => undefined,
    });

    await mgr.initialLoadPromise;
    expect(mgr.state).toEqual({ status: "signedOut", savedProblem: null });
    mgr.dispose();
  });

  it("refuses corrupted saved addresses on initial load without contacting the server", async () => {
    const fetchFn = vi.fn<FetchLike>();
    const store = new MemoryCredentialStore({
      serverUrl: "http://nas/bad/../path",
      token: "ctlr_tok",
      minted: true,
    });
    const mgr = new SessionManager({
      store,
      fetchFn,
      eventStreamer: async () => undefined,
    });

    await mgr.initialLoadPromise;
    expect(mgr.state.status).toBe("signedOut");
    if (mgr.state.status === "signedOut") {
      expect(mgr.state.savedProblem).toContain("cannot be used as written");
    }
    expect(fetchFn).not.toHaveBeenCalled();
    mgr.dispose();
  });

  it("connects, verifies /auth/me, saves credentials, and revokes minted tokens on signOut", async () => {
    const calls: Array<{ url: string; method: string }> = [];
    const fetchFn = vi.fn<FetchLike>(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? "GET";
      calls.push({ url, method });
      if (url.endsWith("/api/v1/auth/me")) {
        return new Response(JSON.stringify(SAMPLE_USER), { status: 200 });
      }
      if (url.endsWith("/api/v1/auth/devices/current") && method === "DELETE") {
        return new Response(null, { status: 204 });
      }
      return new Response("Not Found", { status: 404 });
    });

    const store = new MemoryCredentialStore(null);
    let sseOpenCount = 0;
    const mgr = new SessionManager({
      store,
      fetchFn,
      eventStreamer: async ({ onOpen, signal }) => {
        sseOpenCount += 1;
        onOpen();
        await new Promise<void>((resolve) => {
          signal?.addEventListener("abort", () => resolve(), { once: true });
        });
      },
    });

    await mgr.initialLoadPromise;
    await mgr.connect({
      serverUrl: "http://192.168.1.10:8080",
      token: "ctlr_minted",
      minted: true,
    });

    expect(mgr.state.status).toBe("signedIn");
    expect(mgr.can("library.read")).toBe(true);
    expect(mgr.can("downloads.read")).toBe(false);
    expect(sseOpenCount).toBe(1);
    expect(await store.load()).toEqual({
      serverUrl: "http://192.168.1.10:8080",
      token: "ctlr_minted",
      minted: true,
    });

    const res = await mgr.signOut();
    expect(res).toEqual({ tokenStatus: "Revoked", forgotten: true });
    expect(mgr.state).toEqual({ status: "signedOut", savedProblem: null });
    expect(await store.load()).toBeNull();
    expect(calls.some((c) => c.method === "DELETE" && c.url.endsWith("/api/v1/auth/devices/current"))).toBe(true);
    mgr.dispose();
  });

  it("keeps pasted non-minted tokens unrevoked on signOut", async () => {
    const fetchFn = vi.fn<FetchLike>(async (input) => {
      if (String(input).endsWith("/api/v1/auth/me")) {
        return new Response(JSON.stringify(SAMPLE_USER), { status: 200 });
      }
      return new Response("Unexpected", { status: 500 });
    });

    const store = new MemoryCredentialStore(null);
    const mgr = new SessionManager({
      store,
      fetchFn,
      eventStreamer: async ({ signal }) => {
        await new Promise<void>((resolve) => {
          signal?.addEventListener("abort", () => resolve(), { once: true });
        });
      },
    });

    await mgr.initialLoadPromise;
    await mgr.connect({
      serverUrl: "http://192.168.1.10:8080",
      token: "ctlr_pasted",
      minted: false,
    });

    const res = await mgr.signOut();
    expect(res).toEqual({ tokenStatus: "Kept", forgotten: true });
    mgr.dispose();
  });
});
