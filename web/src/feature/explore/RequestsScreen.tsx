import { useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  formatRelativeOrDate,
  isAbortError,
  Permissions,
  RequestsApi,
  UNKNOWN_VALUE,
  type ApiClient,
  type MediaRequest,
  type ServerEvent,
  type StatusModel,
} from "../../api";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler, usePointerFocusHandlers, useTvFocus } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvConfirmDialog,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

type SignedInSession = Extract<SessionState, { status: "signedIn" }>;
type RequestFilterTab = "all" | "pending" | "approved" | "declined";

type PendingConfirm =
  | { kind: "approve"; request: MediaRequest; manual: boolean }
  | { kind: "reject"; request: MediaRequest; reason: string }
  | { kind: "cancel"; request: MediaRequest };

interface RequestStateDisplay {
  status: StatusModel;
  detail: string | null;
}

const REQUEST_TABS: ReadonlyArray<{ id: RequestFilterTab; label: string }> = [
  { id: "all", label: "All" },
  { id: "pending", label: "Pending" },
  { id: "approved", label: "Approved" },
  { id: "declined", label: "Declined" },
];

const REQUEST_TOPICS = new Set(["requests", "movies", "tv"]);
const POLL_INTERVAL_MS = 15_000;

function hasPermission(signedIn: SignedInSession, permission: string): boolean {
  return signedIn.user?.permissions.includes(permission) === true;
}

function shouldRefreshRequests(event: ServerEvent): boolean {
  return (
    event.type === "resync" ||
    (event.type === "topicChanged" && REQUEST_TOPICS.has(event.topic))
  );
}

function describeError(error: unknown): string {
  if (error instanceof ApiError && error.message.trim().length > 0) {
    return error.message;
  }
  if (error instanceof Error && error.message.trim().length > 0) {
    return error.message;
  }
  return "Something went wrong.";
}

function sentence(text: string | null | undefined): string | null {
  const trimmed = text?.trim() ?? "";
  if (trimmed.length === 0) return null;
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
}

function resolveRequestState(request: MediaRequest, canApprove: boolean): RequestStateDisplay {
  const deliveryMsg = sentence(request.delivery.message);
  switch (request.status) {
    case "pending": {
      const detail =
        request.delivery.phase === "failed" && deliveryMsg
          ? `Last approval failed: ${deliveryMsg}`
          : null;
      return {
        status: {
          label: canApprove ? "Needs review" : "Waiting for review",
          tone: "neutral",
        },
        detail,
      };
    }
    case "approving":
      if (deliveryMsg) {
        return {
          status: { label: "Approval failed", tone: "destructive" },
          detail: `${deliveryMsg}. Retrying automatically.`,
        };
      }
      return { status: { label: "Approving", tone: "signal", live: true }, detail: null };
    case "rejected":
      return {
        status: { label: "Declined", tone: "neutral" },
        detail: sentence(request.decisionNote),
      };
    case "cancelled":
      return { status: { label: "Cancelled", tone: "faint" }, detail: null };
    default:
      break;
  }

  if (request.delivery.available || request.delivery.phase === "available") {
    return { status: { label: "Available", tone: "success" }, detail: null };
  }

  switch (request.delivery.phase) {
    case "downloading": {
      const rawProgress = request.delivery.progress;
      const pct =
        rawProgress != null && Number.isFinite(rawProgress)
          ? Math.floor(Math.max(0, Math.min(1, rawProgress)) * 100)
          : null;
      return {
        status: {
          label: pct != null ? `Downloading ${pct}%` : "Downloading",
          tone: "signal",
          live: true,
        },
        detail: null,
      };
    }
    case "importing":
      return { status: { label: "Importing", tone: "signal", live: true }, detail: null };
    case "searching":
      return { status: { label: "Searching", tone: "neutral" }, detail: null };
    case "failed":
      return { status: { label: "Failed", tone: "destructive" }, detail: deliveryMsg };
    case "paused":
      return { status: { label: "Paused", tone: "neutral" }, detail: null };
    case "cancelled":
      return { status: { label: "Download cancelled", tone: "faint" }, detail: deliveryMsg };
    case "unmonitored":
      return { status: { label: "Unmonitored", tone: "faint" }, detail: null };
    case "removed":
      return { status: { label: "Removed", tone: "faint" }, detail: deliveryMsg };
    case "unknown":
      return { status: { label: "Unknown", tone: "faint" }, detail: deliveryMsg };
    default:
      if (request.status === "available") {
        return { status: { label: "Available", tone: "success" }, detail: null };
      }
      return { status: { label: "Approved", tone: "info" }, detail: null };
  }
}

function filterRequests(requests: MediaRequest[], tab: RequestFilterTab): MediaRequest[] {
  switch (tab) {
    case "all":
      return requests;
    case "pending":
      return requests.filter((r) => r.status === "pending" || r.status === "approving");
    case "approved":
      return requests.filter((r) => r.status === "approved" || r.status === "available");
    case "declined":
      return requests.filter((r) => r.status === "rejected" || r.status === "cancelled");
  }
}

function requesterDisplayName(request: MediaRequest, currentUserId: string | null): string {
  if (currentUserId && request.userId === currentUserId) {
    return "You";
  }
  return request.userName.trim() || "Unknown user";
}

function canOpenInLibrary(request: MediaRequest): boolean {
  return (
    request.libraryId.trim().length > 0 &&
    request.delivery.phase !== "removed" &&
    (request.mediaType === "movie" || request.mediaType === "tv")
  );
}

function FilterChip({
  label,
  active,
  onClick,
}: {
  label: string;
  active: boolean;
  onClick: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  return (
    <button
      type="button"
      data-focusable="true"
      onClick={onClick}
      className={`tv-chip ${active ? "tv-chip--active" : ""}`}
      {...pointer}
    >
      {label}
    </button>
  );
}

function RequestRowItem({
  request,
  serverUrl,
  token,
  canApprove,
  currentUserId,
  defaultFocus,
  onSelect,
}: {
  request: MediaRequest;
  serverUrl: string;
  token: string;
  canApprove: boolean;
  currentUserId: string | null;
  defaultFocus: boolean;
  onSelect: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  const state = resolveRequestState(request, canApprove);
  const titleText = request.year > 0 ? `${request.title} (${request.year})` : request.title;
  const relTime = formatRelativeOrDate(request.createdAt);
  const metaParts: string[] = [mediaLabel(request)];
  if (canApprove) {
    metaParts.push(`Requested by ${requesterDisplayName(request, currentUserId)}`);
  }
  if (relTime !== UNKNOWN_VALUE) {
    metaParts.push(relTime);
  }

  return (
    <button
      type="button"
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      onClick={onSelect}
      className="tv-row-item"
      {...pointer}
    >
      <div style={{ display: "flex", alignItems: "center", minWidth: 0, flex: 1, marginRight: 24 }}>
        <div
          style={{
            width: 84,
            height: 126,
            borderRadius: "var(--radius-sm)",
            overflow: "hidden",
            border: "1px solid var(--color-border)",
            background: "var(--color-raised)",
            flexShrink: 0,
            marginRight: 24,
          }}
        >
          <TvImage
            serverUrl={serverUrl}
            token={token}
            src={request.poster}
            alt={request.title}
            pixelWidth={180}
            style={{ width: "100%", height: "100%", objectFit: "cover" }}
          />
        </div>

        <div style={{ minWidth: 0, flex: 1 }}>
          <div
            style={{
              fontSize: 28,
              fontWeight: 600,
              whiteSpace: "nowrap",
              overflow: "hidden",
              textOverflow: "ellipsis",
            }}
          >
            {titleText}
          </div>
          <div
            className="tabular-nums"
            style={{
              marginTop: 6,
              fontSize: 22,
              color: "var(--color-muted-foreground)",
              whiteSpace: "nowrap",
              overflow: "hidden",
              textOverflow: "ellipsis",
            }}
          >
            {metaParts.join(" · ")}
          </div>
          {state.detail ? (
            <div
              style={{
                marginTop: 6,
                fontSize: 20,
                color: "var(--color-faint-foreground)",
                whiteSpace: "nowrap",
                overflow: "hidden",
                textOverflow: "ellipsis",
              }}
            >
              {state.detail}
            </div>
          ) : null}
        </div>
      </div>

      <div style={{ flexShrink: 0 }}>
        <TvStatusPill status={state.status} />
      </div>
    </button>
  );
}

function RequestActionModal({
  client,
  request,
  canApprove,
  currentUserId,
  busy,
  error,
  onClose,
  onOpenLibrary,
  allowManual,
  onApprove,
  onReject,
  onCancelRequest,
}: {
  request: MediaRequest;
  canApprove: boolean;
  currentUserId: string | null;
  busy: boolean;
  error: string | null;
  onClose: () => void;
  client: ApiClient;
  onOpenLibrary: () => void;
  allowManual: boolean;
  onApprove: (manual: boolean) => void;
  onReject: (reason: string) => void;
  onCancelRequest: () => void;
}) {
  const modalRef = useRef<HTMLDivElement | null>(null);
  const { focusFirstInScope } = useTvFocus();
  const [declineReason, setDeclineReason] = useState("");
  const inputPointer = usePointerFocusHandlers();

  useBackHandler(() => {
    if (!busy) {
      onClose();
    }
    return true;
  }, true);

  useEffect(() => {
    const prev = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const raf = window.requestAnimationFrame(() => {
      focusFirstInScope(modalRef.current);
    });
    return () => {
      window.cancelAnimationFrame(raf);
      prev?.focus({ preventScroll: true });
    };
  }, [focusFirstInScope, request.id]);

  const state = resolveRequestState(request, canApprove);
  const showLibrary = canOpenInLibrary(request);
  const showApprove = canApprove && (request.status === "pending" || request.status === "approving");
  const savedManual = request.delivery.approval?.manual === true;
  const [history, setHistory] = useState("");
  useEffect(() => {
    const controller = new AbortController();
    void RequestsApi.getRequest(client, request.id, controller.signal).then(result => {
      if (controller.signal.aborted) return;
      setHistory((result.events ?? []).slice().sort((a,b) => b.createdAt.localeCompare(a.createdAt))
        .slice(0, 3).map(event => [event.actorName, event.action.replace(/_/g, " "), event.message,
          formatRelativeOrDate(event.createdAt)].filter(Boolean).join(" · ")).join("\n"));
    }, () => {
      if (!controller.signal.aborted) setHistory("Request history is unavailable.");
    });
    return () => controller.abort();
  }, [client, request.id, request.updatedAt]);
  const showDecline = canApprove && request.status === "pending";
  const showCancel =
    Boolean(currentUserId) && request.userId === currentUserId && request.status === "pending";

  const relTime = formatRelativeOrDate(request.createdAt);
  const metaParts = [
    mediaLabel(request),
    canApprove ? `Requested by ${requesterDisplayName(request, currentUserId)}` : null,
    relTime !== UNKNOWN_VALUE ? relTime : null,
  ].filter((part): part is string => Boolean(part));

  let defaultAssigned = false;
  const takeDefaultFocus = () => {
    if (!defaultAssigned) {
      defaultAssigned = true;
      return true;
    }
    return false;
  };

  return (
    <div
      className="tv-dialog-backdrop"
      role="dialog"
      aria-modal="true"
      aria-labelledby="tv-request-modal-title"
    >
      <div ref={modalRef} className="tv-dialog" data-focus-trap="true">
        <div
          style={{
            display: "flex",
            alignItems: "flex-start",
            justifyContent: "space-between",
          }}
        >
          <h2 id="tv-request-modal-title" className="tv-dialog__title" style={{ marginRight: 20 }}>
            {request.year > 0 ? `${request.title} (${request.year})` : request.title}
          </h2>
          <div style={{ flexShrink: 0 }}>
            <TvStatusPill status={state.status} />
          </div>
        </div>

        <p
          className="tabular-nums"
          style={{ margin: "12px 0 0", fontSize: 22, color: "var(--color-muted-foreground)" }}
        >
          {metaParts.join(" · ")}
        </p>

        {request.message && <p className="tv-dialog__message">{request.message}</p>}
        {history && <p className="tv-dialog__message" style={{ whiteSpace: "pre-line" }}>{history}</p>}
        {state.detail ? (
          <p className="tv-dialog__message" style={{ color: "var(--color-foreground)" }}>
            {state.detail}
          </p>
        ) : null}

        {error ? (
          <p
            role="alert"
            style={{ margin: "16px 0 0", fontSize: 22, color: "var(--color-destructive)" }}
          >
            {error}
          </p>
        ) : null}

        {showDecline ? (
          <div className="tv-field" style={{ marginTop: 24, marginBottom: 0 }}>
            <label htmlFor="tv-decline-reason" className="tv-field__label">
              Reason for declining (required)
            </label>
            <input
              id="tv-decline-reason"
              type="text"
              data-focusable="true"
              className="tv-input"
              placeholder="Optional note for requester"
              value={declineReason}
              disabled={busy}
              onChange={(e) => setDeclineReason(e.target.value)}
              {...inputPointer}
            />
          </div>
        ) : null}

        <div style={{ marginTop: 28, display: "flex", flexDirection: "column" }}>
          {showLibrary ? (
            <div style={{ marginBottom: 14 }}>
              <TvButton
                label="Open in library"
                variant="primary"
                defaultFocus={takeDefaultFocus()}
                disabled={busy}
                onClick={onOpenLibrary}
              />
            </div>
          ) : null}

          {showApprove ? (
            <div style={{ marginBottom: 14 }}>
              <TvButton
                label={savedManual ? "Resume manual approval" : "Approve"}
                variant="primary"
                defaultFocus={takeDefaultFocus()}
                disabled={busy}
                onClick={() => onApprove(savedManual)}
              />
            </div>
          ) : null}

          {showApprove && request.status === "pending" && !savedManual && allowManual && ["movie", "tv"].includes(request.mediaType) && (
            <div style={{ marginBottom: 14 }}>
              <TvButton label="Approve and choose release" disabled={busy} onClick={() => onApprove(true)} />
            </div>
          )}
          {showDecline ? (
            <div style={{ marginBottom: 14 }}>
              <TvButton
                label="Decline"
                variant="destructive"
                defaultFocus={takeDefaultFocus()}
                disabled={busy || !declineReason.trim()}
                onClick={() => onReject(declineReason)}
              />
            </div>
          ) : null}

          {showCancel ? (
            <div style={{ marginBottom: 14 }}>
              <TvButton
                label="Cancel request"
                variant="destructive"
                defaultFocus={takeDefaultFocus()}
                disabled={busy}
                onClick={onCancelRequest}
              />
            </div>
          ) : null}

          <div>
            <TvButton
              label="Close"
              variant="secondary"
              defaultFocus={takeDefaultFocus()}
              disabled={busy}
              onClick={onClose}
            />
          </div>
        </div>
      </div>
    </div>
  );
}

export function RequestsScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
  onBack: () => void;
}): JSX.Element {
  const { signedIn, session, onOpenMovie, onOpenSeries, onBack } = props;

  const canRead =
    signedIn.user === null ||
    hasPermission(signedIn, Permissions.REQUESTS_READ) ||
    session.can(Permissions.REQUESTS_READ);
  const currentUserId = signedIn.user?.id ?? null;

  useBackHandler(() => {
    onBack();
    return true;
  }, true);

  const [requests, setRequests] = useState<MediaRequest[]>([]);
  const [serverCanApprove, setServerCanApprove] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadTick, setReloadTick] = useState(0);
  const [selectedTab, setSelectedTab] = useState<RequestFilterTab>("all");
  const [approvalNotice, setApprovalNotice] = useState("");
  const [activeRequestId, setActiveRequestId] = useState<string | null>(null);
  const [pendingConfirm, setPendingConfirm] = useState<PendingConfirm | null>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [sseConnected, setSseConnected] = useState(session.sseConnected);
  const hasLoadedRef = useRef(false);

  useEffect(() => {
    hasLoadedRef.current = false;
    setRequests([]);
    setServerCanApprove(false);
    setLoaded(false);
    setLoading(true);
    setError(null);
    setActiveRequestId(null);
    setPendingConfirm(null);
    setActionError(null);
  }, [signedIn.connection.serverUrl, signedIn.connection.token]);

  useEffect(() => {
    if (!canRead) {
      setLoading(false);
      return;
    }

    const controller = new AbortController();
    let active = true;
    if (!hasLoadedRef.current) setLoading(true);

    void RequestsApi.listRequests(signedIn.api, { limit: 200 }, controller.signal)
      .then((res) => {
        if (!active) return;
        hasLoadedRef.current = true;
        setRequests(res.requests);
        setServerCanApprove(res.canApprove);
        setLoaded(true);
        setError(null);
      })
      .catch((err: unknown) => {
        if (!active || isAbortError(err)) return;
        if (!hasLoadedRef.current) {
          setError(err);
        }
      })
      .finally(() => {
        if (!active) return;
        setLoading(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [canRead, reloadTick, signedIn.api]);

  useEffect(() => {
    const unsubSse = session.subscribeSse(setSseConnected);
    setSseConnected(session.sseConnected);
    const unsubEvents = session.subscribeEvents((event) => {
      if (shouldRefreshRequests(event)) {
        setReloadTick((tick) => tick + 1);
      }
    });
    return () => {
      unsubSse();
      unsubEvents();
    };
  }, [session]);

  useEffect(() => {
    if (!canRead || sseConnected) return;
    const id = window.setInterval(() => {
      setReloadTick((tick) => tick + 1);
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(id);
  }, [canRead, sseConnected]);

  const canApprove =
    serverCanApprove ||
    hasPermission(signedIn, Permissions.REQUESTS_APPROVE) ||
    session.can(Permissions.REQUESTS_APPROVE);

  const filteredRequests = useMemo(
    () => filterRequests(requests, selectedTab),
    [requests, selectedTab],
  );

  const activeRequest = useMemo(
    () => (activeRequestId ? requests.find((r) => r.id === activeRequestId) ?? null : null),
    [activeRequestId, requests],
  );

  const isForbidden =
    !canRead || (!loaded && error instanceof ApiError && error.kind === "Forbidden");

  if (isForbidden) {
    return (
      <div>
        <div className="tv-page-header">
          <TvButton label="Back" variant="secondary" defaultFocus onClick={onBack} />
        </div>
        <TvStatePanel
          title="Requests are not available for this account"
          message="Your account does not have permission to view media requests."
        />
      </div>
    );
  }

  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;

  const handleConfirm = () => {
    if (actionBusy || !pendingConfirm) return;
    setActionBusy(true);
    setActionError(null);

    const req = pendingConfirm.request;
    let work: Promise<MediaRequest>;
    if (pendingConfirm.kind === "approve") {
      work = RequestsApi.approveRequest(
        signedIn.api,
        req,
        pendingConfirm.manual,
      );
    } else if (pendingConfirm.kind === "reject") {
      work = RequestsApi.rejectRequest(signedIn.api, req.id, pendingConfirm.reason);
    } else {
      work = RequestsApi.cancelRequest(signedIn.api, req.id);
    }

    void work
      .then((updated) => {
        const deferred = updated.deferredSeasons ?? [];
        setApprovalNotice(deferred.length
          ? "Approved " + updated.title + ". Waiting for season information: " + deferred.join(", ") + "." : "");
        if (pendingConfirm.kind === "approve" && pendingConfirm.manual && !deferred.length &&
            hasPermission(signedIn, Permissions.LIBRARY_READ) && hasPermission(signedIn, Permissions.LIBRARY_WRITE) && updated.libraryId) {
          if (updated.mediaType === "movie") onOpenMovie(updated.libraryId);
          else if (updated.mediaType === "tv") onOpenSeries(updated.libraryId);
        }
        setPendingConfirm(null);
        setActiveRequestId(null);
        setReloadTick((tick) => tick + 1);
      })
      .catch((err: unknown) => {
        setPendingConfirm(null);
        setActionError(describeError(err));
        if (err instanceof ApiError && err.status === 409) setReloadTick(tick => tick + 1);
      })
      .finally(() => {
        setActionBusy(false);
      });
  };

  const confirmSpec = (() => {
    if (!pendingConfirm) return null;
    const req = pendingConfirm.request;
    if (pendingConfirm.kind === "approve") {
      return {
        title: `Approve ${req.title} · ${mediaLabel(req)}?`,
        message: req.delivery.approval?.manual ? "Resume with manual release selection. No automatic download."
          : pendingConfirm.manual ? "Approve with server defaults and leave release selection to you. No automatic download."
          : "Approve with server defaults. Constellarr will search and may start downloading.",
        confirmLabel: actionBusy ? "Approving…" : "Approve",
        destructive: false,
      };
    }
    if (pendingConfirm.kind === "reject") {
      const trimmedReason = pendingConfirm.reason.trim();
      const requester = requesterDisplayName(req, currentUserId);
      const reasonText = trimmedReason ? ` Reason: "${trimmedReason}".` : "";
      return {
        title: `Decline ${req.title}?`,
        message: `The request for ${req.title} from ${requester} will be declined and removed from the review queue.${reasonText}`,
        confirmLabel: actionBusy ? "Declining…" : "Decline request",
        destructive: true,
      };
    }
    return {
      title: `Cancel request for ${req.title}?`,
      message: "Your pending request will be cancelled and removed from the review queue.",
      confirmLabel: actionBusy ? "Cancelling…" : "Cancel request",
      destructive: true,
    };
  })();

  const emptyCopy = (() => {
    switch (selectedTab) {
      case "all":
        return {
          title: "No requests yet",
          message: "Title requests appear here when people ask to add movies or TV series.",
        };
      case "pending":
        return {
          title: "Nothing waiting for review",
          message: "Title requests appear here when people ask to add movies or TV series.",
        };
      case "approved":
        return {
          title: "No approved requests",
          message: "Switch filters to see requests in other states.",
        };
      case "declined":
        return {
          title: "No declined requests",
          message: "Switch filters to see requests in other states.",
        };
    }
  })();

  return (
    <div>
      <div className="tv-page-header">
        <div style={{ display: "flex", alignItems: "center" }}>
          <div style={{ marginRight: 24 }}>
            <TvButton label="Back" variant="secondary" onClick={onBack} />
          </div>
          <h1 className="tv-page-title">Requests</h1>
        </div>

        <TvButton
          label="Refresh"
          variant="secondary"
          onClick={() => setReloadTick((tick) => tick + 1)}
        />
      </div>

      {approvalNotice && <p role="status" className="tv-page-subtitle">{approvalNotice}</p>}
      <div className="tv-chip-row">
        {REQUEST_TABS.map((tab) => {
          const count = loaded ? filterRequests(requests, tab.id).length : null;
          const label = count !== null ? `${tab.label} (${count})` : tab.label;
          return (
            <FilterChip
              key={tab.id}
              label={label}
              active={selectedTab === tab.id}
              onClick={() => setSelectedTab(tab.id)}
            />
          );
        })}
      </div>

      {loading && !loaded ? (
        <TvStatePanel
          tone="loading"
          title="Loading requests…"
          message="Fetching title requests from the server."
        />
      ) : error !== null && !loaded ? (
        <TvStatePanel
          tone="error"
          title="Could not load requests"
          message={describeError(error)}
          actionLabel="Try again"
          onAction={() => {
            setError(null);
            setLoading(true);
            setReloadTick((tick) => tick + 1);
          }}
        />
      ) : filteredRequests.length === 0 ? (
        <TvStatePanel title={emptyCopy.title} message={emptyCopy.message} />
      ) : (
        <div>
          {filteredRequests.map((req, index) => (
            <RequestRowItem
              key={req.id}
              request={req}
              serverUrl={serverUrl}
              token={token}
              canApprove={canApprove}
              currentUserId={currentUserId}
              defaultFocus={index === 0}
              onSelect={() => {
                setActionError(null);
                setActiveRequestId(req.id);
              }}
            />
          ))}
        </div>
      )}

      {activeRequest && !pendingConfirm ? (
        <RequestActionModal
          client={signedIn.api}
          request={activeRequest}
          canApprove={canApprove}
          currentUserId={currentUserId}
          busy={actionBusy}
          error={actionError}
          onClose={() => {
            if (!actionBusy) {
              setActionError(null);
              setActiveRequestId(null);
            }
          }}
          onOpenLibrary={() => {
            setActiveRequestId(null);
            if (activeRequest.mediaType === "movie") {
              onOpenMovie(activeRequest.libraryId);
            } else {
              onOpenSeries(activeRequest.libraryId);
            }
          }}
          allowManual={session.can(Permissions.LIBRARY_READ) && session.can(Permissions.LIBRARY_WRITE)}
          onApprove={(manual) => {
            setActionError(null);
            setPendingConfirm({ kind: "approve", manual, request: activeRequest });
          }}
          onReject={(reason) => {
            setActionError(null);
            setPendingConfirm({ kind: "reject", request: activeRequest, reason });
          }}
          onCancelRequest={() => {
            setActionError(null);
            setPendingConfirm({ kind: "cancel", request: activeRequest });
          }}
        />
      ) : null}

      {confirmSpec ? (
        <TvConfirmDialog
          open={Boolean(pendingConfirm)}
          title={confirmSpec.title}
          message={confirmSpec.message}
          confirmLabel={confirmSpec.confirmLabel}
          destructive={confirmSpec.destructive}
          onConfirm={handleConfirm}
          onCancel={() => {
            if (!actionBusy) {
              setPendingConfirm(null);
            }
          }}
        />
      ) : null}
    </div>
  );
}

function mediaLabel(request: MediaRequest) {
  if (request.mediaType === "music") return "Music";
  if (request.mediaType !== "tv") return "Movie";
  return request.seasons?.length ? "Seasons " + request.seasons.join(", ") : "Series · All seasons";
}
