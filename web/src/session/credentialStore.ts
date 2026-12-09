import { normalizeServerUrl } from "../api/urlSafety";
import { SavedAddressRefusedError, type SavedConnection } from "./types";

export interface CredentialStore {
  load(): Promise<SavedConnection | null>;
  save(connection: SavedConnection): Promise<void>;
  clear(): Promise<void>;
}

const STORAGE_KEY = "constellarr.tv.connection.v1";

function validateLoaded(raw: unknown): SavedConnection | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const serverUrl = typeof obj.serverUrl === "string" ? obj.serverUrl : "";
  const token = typeof obj.token === "string" ? obj.token : "";
  const minted = obj.minted === true;
  if (!serverUrl || !token) return null;

  const normalized = normalizeServerUrl(serverUrl);
  if (!normalized.ok) {
    throw new SavedAddressRefusedError(serverUrl);
  }
  return {
    serverUrl: normalized.value,
    token,
    minted,
  };
}

/**
 * App-sandboxed localStorage credential store for Tizen/webOS/browser runtimes.
 * Unlike Android Keystore, Smart TV web runtimes do not expose a hardware keystore to public apps;
 * credentials remain isolated to the app's sandbox and minted device tokens are revoked on sign-out.
 */
export class LocalStorageCredentialStore implements CredentialStore {
  private readonly key: string;
  private readonly storage: Storage | null;

  constructor(options: { key?: string; storage?: Storage | null } = {}) {
    this.key = options.key ?? STORAGE_KEY;
    if (options.storage !== undefined) {
      this.storage = options.storage;
    } else if (typeof window !== "undefined") {
      try {
        this.storage = window.localStorage;
      } catch {
        this.storage = null;
      }
    } else {
      this.storage = null;
    }
  }

  async load(): Promise<SavedConnection | null> {
    if (!this.storage) return null;
    const rawText = this.storage.getItem(this.key);
    if (!rawText) return null;
    const parsed: unknown = JSON.parse(rawText);
    return validateLoaded(parsed);
  }

  async save(connection: SavedConnection): Promise<void> {
    if (!this.storage) {
      throw new Error("Local storage is unavailable on this device.");
    }
    const normalized = normalizeServerUrl(connection.serverUrl);
    if (!normalized.ok) {
      throw new SavedAddressRefusedError(connection.serverUrl);
    }
    const payload: SavedConnection = {
      serverUrl: normalized.value,
      token: connection.token,
      minted: connection.minted,
    };
    this.storage.setItem(this.key, JSON.stringify(payload));
  }

  async clear(): Promise<void> {
    if (!this.storage) return;
    this.storage.removeItem(this.key);
  }
}

export class MemoryCredentialStore implements CredentialStore {
  private value: SavedConnection | null = null;

  constructor(initial: SavedConnection | null = null) {
    this.value = initial;
  }

  async load(): Promise<SavedConnection | null> {
    if (!this.value) return null;
    return validateLoaded(this.value);
  }

  async save(connection: SavedConnection): Promise<void> {
    this.value = { ...connection };
  }

  async clear(): Promise<void> {
    this.value = null;
  }
}
