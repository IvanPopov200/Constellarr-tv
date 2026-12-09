// Ported from app/src/main/java/app/constellarr/tv/core/api/RequestsApi.kt.

import type { ApiClient } from "./client";
import type { DiscoveryPermissions } from "./discovery";
import { ApiError, encodeUriComponentStrict } from "./types";

export interface ApprovalState {
  profileId?: string | null;
  rootId?: string | null;
  monitored: boolean;
  monitorMode?: string | null;
}

export interface DeliveryState {
  phase: string;
  available: boolean;
  progress?: number | null;
  done?: number | null;
  total?: number | null;
  message?: string | null;
  attempts?: number | null;
  approval?: ApprovalState | null;
}

export interface MediaRequest {
  id: string;
  userId: string;
  userName: string;
  mediaType: string;
  provider: string;
  providerId: string;
  title: string;
  year: number;
  poster: string;
  status: string;
  message: string;
  decisionNote: string;
  decidedBy: string;
  decidedByName: string;
  decidedAt?: string | null;
  libraryId: string;
  delivery: DeliveryState;
  createdAt: string;
  updatedAt: string;
}

export interface RequestEvent {
  id: number;
  actor: string;
  actorName: string;
  action: string;
  fromStatus: string;
  toStatus: string;
  message: string;
  createdAt: string;
}

export interface RequestComment {
  id: number;
  userId: string;
  userName: string;
  body: string;
  createdAt: string;
}

export interface RequestListResponse {
  requests: MediaRequest[];
  canApprove: boolean;
  permissions: DiscoveryPermissions;
}

export interface RequestDetailResponse {
  request: MediaRequest;
  comments: RequestComment[];
  events: RequestEvent[];
  canApprove: boolean;
  permissions: DiscoveryPermissions;
}

export interface ApproveInput {
  profileId?: string | null;
  rootId?: string | null;
  monitored?: boolean | null;
  monitorMode?: string | null;
  note?: string | null;
}

export interface RequestFilter {
  status?: string | null;
  type?: string | null;
  q?: string | null;
  limit?: number | null;
}

function requestPath(id: string, action = ""): string {
  const encoded = encodeUriComponentStrict(id);
  return action ? `/requests/${encoded}/${action}` : `/requests/${encoded}`;
}

function parseTimestampMillis(raw: string): number {
  const ts = Date.parse(raw);
  return Number.isFinite(ts) ? ts : 0;
}

function approvalEqual(a: ApprovalState | null | undefined, b: ApprovalState | null | undefined): boolean {
  if (a == null && b == null) return true;
  if (a == null || b == null) return false;
  return (
    (a.profileId ?? null) === (b.profileId ?? null) &&
    (a.rootId ?? null) === (b.rootId ?? null) &&
    a.monitored === b.monitored &&
    (a.monitorMode ?? null) === (b.monitorMode ?? null)
  );
}

export const RequestsApi = {
  listRequests(
    client: ApiClient,
    filter: RequestFilter = {},
    signal?: AbortSignal,
  ): Promise<RequestListResponse> {
    return client.get<RequestListResponse>("/requests", {
      query: {
        status: filter.status,
        type: filter.type,
        q: filter.q,
        limit: filter.limit,
      },
      signal,
    });
  },

  async listRequestsIn(
    client: ApiClient,
    statuses: string[],
    signal?: AbortSignal,
  ): Promise<RequestListResponse> {
    if (statuses.length === 0) {
      return {
        requests: [],
        canApprove: false,
        permissions: { approve: false, requestsWrite: false, libraryWrite: false },
      };
    }
    const lists = await Promise.all(
      statuses.map((status) => RequestsApi.listRequests(client, { status, limit: 200 }, signal)),
    );
    const first = lists[0]!;
    const merged = lists
      .flatMap((item) => item.requests)
      .sort((a, b) => parseTimestampMillis(b.createdAt) - parseTimestampMillis(a.createdAt));
    return { ...first, requests: merged };
  },

  getRequest(client: ApiClient, id: string, signal?: AbortSignal): Promise<RequestDetailResponse> {
    return client.get<RequestDetailResponse>(requestPath(id), { signal });
  },

  // Guard against stale approval choices when another approver or retry modified them.
  async approveRequest(
    client: ApiClient,
    id: string,
    input: ApproveInput = {},
    described: ApprovalState | null = null,
  ): Promise<MediaRequest> {
    const saved = (await RequestsApi.getRequest(client, id)).request.delivery.approval ?? null;
    if (!approvalEqual(saved, described)) {
      throw new ApiError(
        "Invalid",
        "The saved choices changed. Check them, then approve again.",
        409,
      );
    }
    const payload: Record<string, unknown> = {};
    if (input.profileId != null) payload.profileId = input.profileId;
    if (input.rootId != null) payload.rootId = input.rootId;
    if (input.monitored != null) payload.monitored = input.monitored;
    if (input.monitorMode != null) payload.monitorMode = input.monitorMode;
    if (input.note != null) payload.note = input.note;
    return client.post<MediaRequest>(requestPath(id, "approve"), payload);
  },

  rejectRequest(client: ApiClient, id: string, reason: string): Promise<MediaRequest> {
    return client.post<MediaRequest>(requestPath(id, "reject"), { reason: reason.trim() });
  },

  cancelRequest(client: ApiClient, id: string): Promise<MediaRequest> {
    return client.post<MediaRequest>(requestPath(id, "cancel"));
  },

  commentOnRequest(client: ApiClient, id: string, body: string): Promise<RequestComment> {
    return client.post<RequestComment>(requestPath(id, "comments"), { body: body.trim() });
  },

  latestRequestFor(
    requests: MediaRequest[],
    userId: string | null | undefined,
    mediaType: string,
    imdbId: string | null | undefined,
  ): MediaRequest | null {
    if (!userId || !imdbId) return null;
    const targetImdb = imdbId.toLowerCase();
    let best: MediaRequest | null = null;
    let bestTs = -1;
    for (const req of requests) {
      if (
        req.userId === userId &&
        req.mediaType === mediaType &&
        req.providerId.toLowerCase() === targetImdb
      ) {
        const ts = parseTimestampMillis(req.createdAt);
        if (best === null || ts > bestTs) {
          best = req;
          bestTs = ts;
        }
      }
    }
    return best;
  },
};
