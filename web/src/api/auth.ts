// Ported from app/src/main/java/app/constellarr/tv/core/api/AuthApi.kt.

import type { ApiClient } from "./client";
import { ApiError } from "./types";

export const Permissions = {
  LIBRARY_READ: "library.read",
  LIBRARY_WRITE: "library.write",
  DOWNLOADS_READ: "downloads.read",
  DOWNLOADS_WRITE: "downloads.write",
  REQUESTS_READ: "requests.read",
  REQUESTS_WRITE: "requests.write",
  REQUESTS_APPROVE: "requests.approve",
  SUBTITLES_READ: "subtitles.read",
  SUBTITLES_WRITE: "subtitles.write",
  SETTINGS_READ: "settings.read",
  SETTINGS_WRITE: "settings.write",
  USERS_MANAGE: "users.manage",
  MIGRATION_MANAGE: "migration.manage",
  BACKUPS_MANAGE: "backups.manage",
  MONITORING_READ: "monitoring.read",
} as const;

export interface AuthUser {
  id: string;
  name: string;
  active: boolean;
  roles: string[];
  permissions: string[];
  createdAt: string;
  lastLoginAt?: string | null;
  jellyfinId: string;
  jellyfinRemoved?: boolean;
  hasPassword: boolean;
}

export interface AuthStatus {
  setupRequired: boolean;
  jellyfin: boolean;
}

export type SignInMethod = "local" | "jellyfin";

export interface DeviceAccess {
  user: AuthUser;
  token: string;
  id: string;
}

function notConstellarr(): ApiError {
  return new ApiError("NotFound", "This address answers, but not as a Constellarr server.", 404);
}

export const AuthApi = {
  async status(client: ApiClient, signal?: AbortSignal): Promise<AuthStatus> {
    let raw: unknown;
    try {
      raw = await client.get<unknown>("/auth/status", { signal });
    } catch (error) {
      if (error instanceof ApiError && (error.kind === "NotFound" || error.kind === "Unauthorized")) {
        throw notConstellarr();
      }
      throw error;
    }
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
      throw notConstellarr();
    }
    const obj = raw as Record<string, unknown>;
    if (typeof obj.setupRequired !== "boolean") {
      throw notConstellarr();
    }
    return {
      setupRequired: obj.setupRequired,
      jellyfin: obj.jellyfin === true,
    };
  },

  me(client: ApiClient, signal?: AbortSignal): Promise<AuthUser> {
    return client.get<AuthUser>("/auth/me", { signal });
  },

  signIn(
    client: ApiClient,
    name: string,
    password: string,
    method: SignInMethod,
    device: string,
    signal?: AbortSignal,
  ): Promise<DeviceAccess> {
    return client.post<DeviceAccess>(
      "/auth/devices",
      { name, password, method, device },
      { signal },
    );
  },

  pair(
    client: ApiClient,
    code: string,
    device: string,
    signal?: AbortSignal,
  ): Promise<DeviceAccess> {
    return client.post<DeviceAccess>(
      "/auth/devices/pair",
      { code, device },
      { signal },
    );
  },

  revokeDevice(client: ApiClient, signal?: AbortSignal): Promise<void> {
    return client.deleteVoid("/auth/devices/current", { signal });
  },
};
