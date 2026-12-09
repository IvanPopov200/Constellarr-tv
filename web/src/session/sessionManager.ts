// Ported from app/src/main/java/app/constellarr/tv/core/session/SessionManager.kt.

import { AuthApi, type AuthUser } from "../api/auth";
import { ApiClient, type FetchLike } from "../api/client";
import { type ServerEvent, streamEvents, type StreamEventsOptions } from "../api/events";
import { ApiError } from "../api/types";
import type { CredentialStore } from "./credentialStore";
import {
  connectionEquals,
  SavedAddressRefusedError,
  type SavedConnection,
  type SignOutResult,
  type TokenSignOutStatus,
} from "./types";

export type SessionState =
  | { status: "loading" }
  | { status: "signedOut"; savedProblem: string | null }
  | {
      status: "signedIn";
      connection: SavedConnection;
      user: AuthUser | null;
      unreachable: boolean;
      api: ApiClient;
    };

export type EventStreamer = (options: StreamEventsOptions) => Promise<void>;

export interface SessionManagerOptions {
  store: CredentialStore;
  fetchFn?: FetchLike;
  sseIdleTimeoutMs?: number;
  recheckTimeoutMs?: number;
  revokeTimeoutMs?: number;
  sseInitialBackoffMs?: number;
  sseMaxBackoffMs?: number;
  eventStreamer?: EventStreamer;
}

function delayMs(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    if (signal?.aborted) {
      resolve();
      return;
    }
    const timer = globalThis.setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      globalThis.clearTimeout(timer);
      resolve();
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}

export class SessionManager {
  private readonly store: CredentialStore;
  private readonly fetchFn?: FetchLike;
  private readonly sseIdleTimeoutMs: number;
  private readonly recheckTimeoutMs: number;
  private readonly revokeTimeoutMs: number;
  private readonly sseInitialBackoffMs: number;
  private readonly sseMaxBackoffMs: number;
  private readonly eventStreamer: EventStreamer;

  private stateValue: SessionState = { status: "loading" };
  private sseConnectedValue = false;
  private isForeground = true;
  private disposed = false;

  private sseGeneration = 0;
  private sseAbort: AbortController | null = null;

  private recheckAbort: AbortController | null = null;
  private recheckTarget: SavedConnection | null = null;
  private recheckAgain = false;

  private readonly stateListeners = new Set<(state: SessionState) => void>();
  private readonly sseListeners = new Set<(connected: boolean) => void>();
  private readonly eventListeners = new Set<(event: ServerEvent) => void>();

  readonly initialLoadPromise: Promise<void>;

  constructor(options: SessionManagerOptions) {
    this.store = options.store;
    this.fetchFn = options.fetchFn;
    this.sseIdleTimeoutMs = options.sseIdleTimeoutMs ?? 50_000;
    this.recheckTimeoutMs = options.recheckTimeoutMs ?? 15_000;
    this.revokeTimeoutMs = options.revokeTimeoutMs ?? 5_000;
    this.sseInitialBackoffMs = options.sseInitialBackoffMs ?? 2_000;
    this.sseMaxBackoffMs = options.sseMaxBackoffMs ?? 30_000;
    this.eventStreamer = options.eventStreamer ?? streamEvents;

    this.initialLoadPromise = this.loadInitial();
  }

  get state(): SessionState {
    return this.stateValue;
  }

  get sseConnected(): boolean {
    return this.sseConnectedValue;
  }

  subscribeState(listener: (state: SessionState) => void): () => void {
    this.stateListeners.add(listener);
    return () => this.stateListeners.delete(listener);
  }

  subscribeSse(listener: (connected: boolean) => void): () => void {
    this.sseListeners.add(listener);
    return () => this.sseListeners.delete(listener);
  }

  subscribeEvents(listener: (event: ServerEvent) => void): () => void {
    this.eventListeners.add(listener);
    return () => this.eventListeners.delete(listener);
  }

  can(permission: string): boolean {
    if (this.stateValue.status !== "signedIn") return false;
    return this.stateValue.user?.permissions.includes(permission) === true;
  }

  async connect(saved: SavedConnection): Promise<void> {
    const verifyClient = new ApiClient({
      serverUrl: saved.serverUrl,
      token: saved.token,
      fetchFn: this.fetchFn,
    });
    const user = await AuthApi.me(verifyClient);
    await this.store.save(saved);
    this.cancelRecheck();
    this.stopSse();

    const api = this.createApiClient(saved);
    this.setState({
      status: "signedIn",
      connection: saved,
      user,
      unreachable: false,
      api,
    });
    if (this.isForeground && !this.disposed) {
      this.startSseFor(saved, api);
    }
  }

  async signOut(): Promise<SignOutResult> {
    if (this.stateValue.status !== "signedIn") {
      return { tokenStatus: "Revoked", forgotten: true };
    }
    const { connection, api } = this.stateValue;
    const revokeClient = api.withoutAuthCallback();

    this.cancelRecheck();
    this.stopSse();
    this.setState({ status: "signedOut", savedProblem: null });

    const revokePromise: Promise<TokenSignOutStatus> | null = connection.minted
      ? this.revokeMintedToken(revokeClient)
      : null;

    const forgotten = await this.clearStoreIfSignedOut();
    const tokenStatus: TokenSignOutStatus = revokePromise ? await revokePromise : "Kept";
    return { tokenStatus, forgotten };
  }

  recheckAuth(): void {
    if (this.disposed || this.stateValue.status !== "signedIn") return;
    const targetConnection = this.stateValue.connection;
    const checkClient = this.stateValue.api.withoutAuthCallback();

    if (this.recheckAbort && connectionEquals(this.recheckTarget, targetConnection)) {
      this.recheckAgain = true;
      return;
    }

    this.cancelRecheck();
    const controller = new AbortController();
    this.recheckAbort = controller;
    this.recheckTarget = targetConnection;
    this.recheckAgain = false;

    if (this.stateValue.unreachable) {
      this.updateIfSameConnection(targetConnection, (cur) => ({ ...cur, unreachable: false }));
    }

    const timer = globalThis.setTimeout(() => controller.abort(), this.recheckTimeoutMs);

    void (async () => {
      try {
        const user = await AuthApi.me(checkClient, controller.signal);
        this.updateIfSameConnection(targetConnection, (cur) => ({
          ...cur,
          user,
          unreachable: false,
        }));
      } catch (err) {
        if (controller.signal.aborted && this.recheckAbort !== controller) {
          return;
        }
        if (err instanceof ApiError && err.kind === "Unauthorized") {
          await this.forgetConnection(targetConnection);
        } else {
          this.updateIfSameConnection(targetConnection, (cur) => ({
            ...cur,
            unreachable: true,
          }));
        }
      } finally {
        globalThis.clearTimeout(timer);
        const shouldRunAgain =
          this.recheckAbort === controller &&
          this.recheckAgain &&
          connectionEquals(this.recheckTarget, targetConnection);
        if (this.recheckAbort === controller) {
          this.recheckAbort = null;
          this.recheckTarget = null;
          this.recheckAgain = false;
        }
        if (
          shouldRunAgain &&
          !this.disposed &&
          this.stateValue.status === "signedIn" &&
          connectionEquals(this.stateValue.connection, targetConnection)
        ) {
          this.recheckAuth();
        }
      }
    })();
  }

  onForeground(): void {
    if (this.disposed) return;
    this.isForeground = true;
    if (this.stateValue.status !== "signedIn") return;
    if (!this.sseAbort) {
      this.startSseFor(this.stateValue.connection, this.stateValue.api);
    }
    if (this.stateValue.user === null || this.stateValue.unreachable) {
      this.recheckAuth();
    }
  }

  onBackground(): void {
    this.isForeground = false;
    this.stopSse();
  }

  dispose(): void {
    this.disposed = true;
    this.cancelRecheck();
    this.stopSse();
    this.stateListeners.clear();
    this.sseListeners.clear();
    this.eventListeners.clear();
  }

  private setState(next: SessionState): void {
    this.stateValue = next;
    for (const listener of this.stateListeners) {
      listener(next);
    }
  }

  private setSseConnected(connected: boolean): void {
    if (this.sseConnectedValue === connected) return;
    this.sseConnectedValue = connected;
    for (const listener of this.sseListeners) {
      listener(connected);
    }
  }

  private emitEvent(event: ServerEvent): void {
    for (const listener of this.eventListeners) {
      listener(event);
    }
  }

  private createApiClient(connection: SavedConnection): ApiClient {
    return new ApiClient({
      serverUrl: connection.serverUrl,
      token: connection.token,
      fetchFn: this.fetchFn,
      onAuthFailure: (status) => {
        if (status === 401 || status === 403) {
          this.recheckAuth();
        }
      },
    });
  }

  private async loadInitial(): Promise<void> {
    let loaded: SavedConnection | null = null;
    try {
      loaded = await this.store.load();
    } catch (err) {
      if (err instanceof SavedAddressRefusedError) {
        this.setState({ status: "signedOut", savedProblem: err.message });
      } else {
        this.setState({
          status: "signedOut",
          savedProblem: "Could not read the saved connection. Connect again.",
        });
      }
      return;
    }

    if (this.disposed) return;
    if (!loaded) {
      if (this.stateValue.status === "loading") {
        this.setState({ status: "signedOut", savedProblem: null });
      }
      return;
    }

    const api = this.createApiClient(loaded);
    this.setState({
      status: "signedIn",
      connection: loaded,
      user: null,
      unreachable: false,
      api,
    });
    this.recheckAuth();
    if (this.isForeground) {
      this.startSseFor(loaded, api);
    }
  }

  private async revokeMintedToken(client: ApiClient): Promise<TokenSignOutStatus> {
    const controller = new AbortController();
    const timer = globalThis.setTimeout(() => controller.abort(), this.revokeTimeoutMs);
    try {
      await AuthApi.revokeDevice(client, controller.signal);
      return "Revoked";
    } catch (err) {
      if (err instanceof ApiError && err.kind === "Unauthorized") {
        // A token the server already rejects is effectively revoked.
        return "Revoked";
      }
      return "Unrevoked";
    } finally {
      globalThis.clearTimeout(timer);
    }
  }

  private updateIfSameConnection(
    connection: SavedConnection,
    transform: (
      current: Extract<SessionState, { status: "signedIn" }>,
    ) => Extract<SessionState, { status: "signedIn" }>,
  ): void {
    if (this.stateValue.status !== "signedIn") return;
    if (connectionEquals(this.stateValue.connection, connection)) {
      this.setState(transform(this.stateValue));
    }
  }

  private async forgetConnection(connection: SavedConnection): Promise<void> {
    if (this.stateValue.status !== "signedIn") return;
    if (!connectionEquals(this.stateValue.connection, connection)) return;
    this.stopSse();
    this.setState({ status: "signedOut", savedProblem: null });
    await this.clearStoreIfSignedOut();
  }

  private async clearStoreIfSignedOut(): Promise<boolean> {
    try {
      if (this.stateValue.status === "signedOut") {
        await this.store.clear();
      }
      return true;
    } catch {
      return false;
    }
  }

  private cancelRecheck(): void {
    this.recheckAgain = false;
    this.recheckTarget = null;
    if (this.recheckAbort) {
      this.recheckAbort.abort();
      this.recheckAbort = null;
    }
  }

  private stopSse(): void {
    this.sseGeneration += 1;
    if (this.sseAbort) {
      this.sseAbort.abort();
      this.sseAbort = null;
    }
    this.setSseConnected(false);
  }

  private startSseFor(connection: SavedConnection, api: ApiClient): void {
    this.stopSse();
    const generation = ++this.sseGeneration;
    const controller = new AbortController();
    this.sseAbort = controller;
    const streamClient = api.withoutAuthCallback();

    void (async () => {
      let attempt = 0;
      while (
        !this.disposed &&
        this.isForeground &&
        !controller.signal.aborted &&
        this.sseGeneration === generation &&
        this.stateValue.status === "signedIn" &&
        connectionEquals(this.stateValue.connection, connection)
      ) {
        try {
          await this.eventStreamer({
            client: streamClient,
            idleTimeoutMs: this.sseIdleTimeoutMs,
            signal: controller.signal,
            onOpen: () => {
              attempt = 0;
              if (this.sseGeneration === generation) {
                this.setSseConnected(true);
              }
            },
            onEvent: (event) => {
              if (this.sseGeneration !== generation) return;
              this.emitEvent(event);
              if (event.type === "accountChanged" || event.type === "signedOut") {
                this.recheckAuth();
              }
            },
          });
        } catch (err) {
          if (err instanceof ApiError && err.kind === "Unauthorized" && this.sseGeneration === generation) {
            this.recheckAuth();
          }
        } finally {
          if (this.sseGeneration === generation) {
            this.setSseConnected(false);
          }
        }

        if (
          this.disposed ||
          !this.isForeground ||
          controller.signal.aborted ||
          this.sseGeneration !== generation ||
          this.stateValue.status !== "signedIn" ||
          !connectionEquals(this.stateValue.connection, connection)
        ) {
          break;
        }

        const shift = Math.min(attempt, 10);
        const waitMs = Math.min(this.sseMaxBackoffMs, this.sseInitialBackoffMs * (1 << shift));
        attempt += 1;
        await delayMs(waitMs, controller.signal);
      }

      if (this.sseAbort === controller) {
        this.sseAbort = null;
      }
    })();
  }
}
