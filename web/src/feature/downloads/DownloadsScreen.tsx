import { useCallback, useEffect, useMemo, useRef, useState, type JSX } from "react";
import {
  ApiError,
  DownloadsApi,
  formatBytes,
  formatDuration,
  formatEpisodeCode,
  formatSpeed,
  isAbortError,
  patchDownloadJobs,
  patchTorrentJobs,
  Permissions,
  type DownloadJob,
  type DownloadStorage,
  type JobLink,
  type ServerEvent,
  type StatusModel,
  type TorrentJob,
  type TransferPolicy,
} from "../../api";
import type { SessionManager, SessionState } from "../../session";
import { useBackHandler, usePointerFocusHandlers, useTvFocus } from "../../ui/focus";
import { TvImage } from "../../ui/TvImage";
import {
  TvButton,
  TvConfirmDialog,
  TvProgressBar,
  TvStatePanel,
  TvStatusPill,
} from "../../ui/TvPrimitives";

type SignedInSession = Extract<SessionState, { status: "signedIn" }>;
type TransferProtocol = "Usenet" | "Torrent";
type TransferGroup = "Active" | "Attention" | "Finished";
type DownloadsTab = "queue" | "finished";

type TransferAction =
  | "Pause"
  | "Resume"
  | "Retry"
  | "Reimport"
  | "Cancel"
  | "Dismiss"
  | "Remove"
  | "Delete";

interface Transfer {
  key: string;
  id: string;
  protocol: TransferProtocol;
  title: string;
  release: string;
  link: JobLink | null;
  status: StatusModel;
  group: TransferGroup;
  percent: number | null;
  bytesDone: number;
  bytesTotal: number;
  bytesPerSecond: number;
  remainingSeconds: number | null;
  error: string | null;
  addedAt: string;
  finishedAt: string;
  actions: TransferAction[];
}

interface TransferQueue {
  active: Transfer[];
  attention: Transfer[];
  finished: Transfer[];
}

interface TransferConfirmation {
  title: string;
  message: string;
  confirmLabel: string;
  destructive: boolean;
}

interface PendingTransferConfirm {
  transfer: Transfer;
  action: TransferAction;
  confirmation: TransferConfirmation;
}

const POLL_INTERVAL_MS = 10_000;
const IMPORT_FAILED_MESSAGE = "The library could not import this download.";
const KEPT_NOTICE =
  "What has downloaded so far is kept for at least a day; a Retry within that time picks up where it stopped, and one after it starts over.";
const RETRY_SUFFIX_REGEX = /;\s*retry the download$/i;

const HELD_STATUS: StatusModel = { label: "Held", tone: "neutral" };
const FINISHED_STATUS: StatusModel = { label: "Finished", tone: "neutral" };
const SEEDING_STATUS: StatusModel = { label: "Seeding", tone: "neutral" };
const CANCELLED_STATUS: StatusModel = { label: "Cancelled", tone: "faint" };
const REPLACED_FAILED_STATUS: StatusModel = { label: "Failed", tone: "faint" };
const QUEUED_STATUS: StatusModel = { label: "Queued", tone: "neutral" };
const IMPORTING_STATUS: StatusModel = { label: "Importing", tone: "signal", live: true };

function stageStatus(label: string, live = false): StatusModel {
  return live ? { label, tone: "signal", live: true } : { label, tone: "neutral" };
}

function downloadingStatus(percent: number): StatusModel {
  const pct = Math.floor(Math.max(0, Math.min(100, Number.isFinite(percent) ? percent : 0)));
  return { label: `Downloading ${pct}%`, tone: "signal", live: true };
}

function failedStatus(reason?: string | null): StatusModel {
  const trimmed = reason?.trim() ?? "";
  return { label: trimmed ? `Failed — ${trimmed}` : "Failed", tone: "destructive" };
}

function sentence(text: string | null | undefined): string {
  const trimmed = (text ?? "").trim().replace(RETRY_SUFFIX_REGEX, "");
  if (trimmed.length === 0) return "";
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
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

function linkLabel(link: JobLink): string {
  if (link.mediaType === "music") {
    return link.artist && link.artist.trim().length > 0
      ? `${link.artist} – ${link.title}`
      : link.title;
  }
  const episodes = link.episodes;
  if (link.mediaType === "movie" || episodes.length === 0) return link.title;
  const first = episodes[0]!;
  const last = episodes[episodes.length - 1]!;
  if (episodes.length === 1) {
    return `${link.title} · ${formatEpisodeCode(first.season, first.episode)}`;
  }
  const contiguous =
    first.season === last.season && last.episode - first.episode === episodes.length - 1;
  const suffix = contiguous
    ? `${formatEpisodeCode(first.season, first.episode)}–E${String(last.episode).padStart(2, "0")}`
    : `${episodes.length} episodes`;
  return `${link.title} · ${suffix}`;
}

function jobActions(job: DownloadJob): TransferAction[] {
  const live = job.status !== "completed" && job.status !== "failed" && job.status !== "cancelled";
  const failed = job.status === "failed" && !job.replaced;
  const actions: TransferAction[] = [];
  if (job.status === "paused") actions.push("Resume");
  if (live && job.status !== "paused") actions.push("Pause");
  if (failed || job.status === "cancelled") actions.push("Retry");
  if (live) actions.push("Cancel");
  if (failed) actions.push("Dismiss");
  return actions;
}

function torrentActions(job: TorrentJob): TransferAction[] {
  const extracting = job.processing?.state === "pending" || job.processing?.state === "running";
  const done =
    (job.status === "completed" || job.status === "failed" || job.status === "cancelled") &&
    !extracting;
  const importFailed = job.processing?.state === "failed";
  const reimport = importFailed && job.status === "seeding";
  const stopped =
    job.status === "failed" || job.status === "cancelled" || (importFailed && !reimport);
  const actions: TransferAction[] = [];
  if (job.status === "paused") actions.push("Resume");
  if (!done && job.status !== "paused") actions.push("Pause");
  if (stopped) actions.push("Retry");
  if (reimport) actions.push("Reimport");
  if (!done && job.status !== "seeding") actions.push("Cancel");
  if (done || job.status === "seeding") {
    actions.push("Remove");
    actions.push("Delete");
  }
  return actions;
}

function finishedStage(link: JobLink | null | undefined): {
  status: StatusModel;
  group: TransferGroup;
  error: string | null;
} {
  if (link?.import === "pending") {
    return { status: IMPORTING_STATUS, group: "Active", error: null };
  }
  if (link?.import === "failed") {
    return {
      status: failedStatus(IMPORT_FAILED_MESSAGE),
      group: "Attention",
      error: IMPORT_FAILED_MESSAGE,
    };
  }
  return { status: FINISHED_STATUS, group: "Finished", error: null };
}

function percentOf(done: number, total: number): number {
  if (total <= 0) return 0;
  return Math.max(0, Math.min(100, Math.floor((done / total) * 100)));
}

function fromDownloadJob(job: DownloadJob, paused: boolean): Transfer {
  const remaining = job.bytesTotal - job.bytesDone;
  const remainingSeconds =
    job.status === "downloading" && job.bytesPerSecond > 0 && remaining > 0
      ? remaining / job.bytesPerSecond
      : null;
  const errText = job.error?.trim() ? sentence(job.error) : null;
  const percent =
    job.bytesTotal > 0
      ? percentOf(job.bytesDone, job.bytesTotal)
      : percentOf(job.segmentsDone, job.segmentsTotal);

  const base: Transfer = {
    key: `Usenet:${job.id}`,
    id: job.id,
    protocol: "Usenet",
    title: job.link ? linkLabel(job.link) : job.title,
    release: job.title,
    link: job.link ?? null,
    status: QUEUED_STATUS,
    group: "Active",
    percent,
    bytesDone: job.bytesDone,
    bytesTotal: job.bytesTotal,
    bytesPerSecond: job.bytesPerSecond,
    remainingSeconds,
    error: errText,
    addedAt: job.createdAt,
    finishedAt: job.finishedAt ?? job.updatedAt,
    actions: jobActions(job),
  };

  if (paused && (job.status === "queued" || job.status === "downloading")) {
    return { ...base, status: HELD_STATUS, group: "Active", percent };
  }

  switch (job.status) {
    case "queued":
      return { ...base, status: QUEUED_STATUS, group: "Active", percent };
    case "downloading":
      return { ...base, status: downloadingStatus(percent), group: "Active", percent };
    case "verifying":
    case "repairing":
    case "extracting":
      return { ...base, status: stageStatus(sentence(job.status), true), group: "Active", percent };
    case "paused":
      return {
        ...base,
        status: stageStatus(job.pauseReason === "manual" ? "Paused by you" : "Paused"),
        group: "Active",
        percent,
      };
    case "cancelled":
      return { ...base, status: CANCELLED_STATUS, group: "Finished", percent: null };
    case "failed":
      if (job.replaced) {
        return { ...base, status: REPLACED_FAILED_STATUS, group: "Finished", percent: null };
      }
      return { ...base, status: failedStatus(errText), group: "Attention", percent: null };
    case "completed": {
      const next = finishedStage(job.link);
      return {
        ...base,
        status: next.status,
        group: next.group,
        error: next.error ?? errText,
        percent: next.group === "Active" ? 100 : null,
      };
    }
    default:
      return {
        ...base,
        status: stageStatus(sentence(job.status) || "Queued"),
        group: "Active",
        percent,
      };
  }
}

function fromTorrentJob(job: TorrentJob, paused: boolean): Transfer {
  const name = job.title?.trim() || job.name.trim() || job.infoHash;
  const processing = job.processing?.state ?? null;
  let errText: string | null = null;
  if (processing === "failed") {
    errText = sentence(
      job.processing?.error?.trim() || "The download could not be prepared for import.",
    );
  } else if (job.error?.trim()) {
    errText = sentence(job.error);
  }

  const percent =
    job.status === "completed" || job.status === "seeding"
      ? 100
      : job.bytesTotal > 0
        ? percentOf(job.bytesDone, job.bytesTotal)
        : percentOf(job.piecesDone, job.piecesTotal);

  const base: Transfer = {
    key: `Torrent:${job.id}`,
    id: job.id,
    protocol: "Torrent",
    title: job.link ? linkLabel(job.link) : name,
    release: job.name.trim() || name,
    link: job.link ?? null,
    status: QUEUED_STATUS,
    group: "Active",
    percent,
    bytesDone: job.bytesDone,
    bytesTotal: job.bytesTotal,
    bytesPerSecond: job.downloadRate,
    remainingSeconds: job.status === "downloading" && job.etaSeconds > 0 ? job.etaSeconds : null,
    error: errText,
    addedAt: job.addedAt,
    finishedAt: job.completedAt ?? job.updatedAt,
    actions: torrentActions(job),
  };

  if (processing === "pending" || processing === "running") {
    return { ...base, status: stageStatus("Extracting", true), group: "Active", percent };
  }
  if (processing === "failed") {
    return { ...base, status: failedStatus(errText), group: "Attention", percent: null };
  }
  if (paused && (job.status === "queued" || job.status === "downloading")) {
    return { ...base, status: HELD_STATUS, group: "Active", percent };
  }

  switch (job.status) {
    case "queued":
      return { ...base, status: QUEUED_STATUS, group: "Active", percent };
    case "metadata":
      return { ...base, status: stageStatus("Finding metadata", true), group: "Active", percent };
    case "checking":
      return { ...base, status: stageStatus("Checking", true), group: "Active", percent };
    case "downloading":
      return { ...base, status: downloadingStatus(percent), group: "Active", percent };
    case "paused":
      return { ...base, status: stageStatus("Paused"), group: "Active", percent };
    case "seeding": {
      const next = finishedStage(job.link);
      if (next.group === "Finished") {
        return { ...base, status: SEEDING_STATUS, group: "Active", percent };
      }
      return {
        ...base,
        status: next.status,
        group: next.group,
        error: next.error ?? errText,
        percent: next.group === "Active" ? 100 : null,
      };
    }
    case "cancelled":
      return { ...base, status: CANCELLED_STATUS, group: "Finished", percent: null };
    case "failed":
      return { ...base, status: failedStatus(errText), group: "Attention", percent: null };
    case "completed": {
      const next = finishedStage(job.link);
      return {
        ...base,
        status: next.status,
        group: next.group,
        error: next.error ?? errText,
        percent: next.group === "Active" ? 100 : null,
      };
    }
    default:
      return {
        ...base,
        status: stageStatus(sentence(job.status) || "Queued"),
        group: "Active",
        percent,
      };
  }
}

function parseEpochMs(iso: string): number {
  const ts = Date.parse(iso);
  return Number.isFinite(ts) ? ts : 0;
}

function buildQueue(
  usenet: DownloadJob[],
  torrents: TorrentJob[],
  paused: boolean,
): TransferQueue {
  const all: Transfer[] = [
    ...usenet.map((j) => fromDownloadJob(j, paused)),
    ...torrents.map((t) => fromTorrentJob(t, paused)),
  ];
  const byAddedAsc = (a: Transfer, b: Transfer) =>
    parseEpochMs(a.addedAt) - parseEpochMs(b.addedAt) || a.id.localeCompare(b.id);
  const byFinishedDesc = (a: Transfer, b: Transfer) =>
    parseEpochMs(b.finishedAt) - parseEpochMs(a.finishedAt) || a.id.localeCompare(b.id);

  return {
    active: all.filter((t) => t.group === "Active").sort(byAddedAsc),
    attention: all.filter((t) => t.group === "Attention").sort(byFinishedDesc),
    finished: all
      .filter((t) => t.group === "Finished")
      .sort(byFinishedDesc)
      .slice(0, DownloadsApi.HISTORY_LIMIT),
  };
}

function liveFigures(transfer: Transfer): string {
  if (transfer.bytesPerSecond <= 0 || transfer.group !== "Active") return "";
  const left =
    transfer.remainingSeconds !== null ? ` · ${formatDuration(transfer.remainingSeconds)} left` : "";
  return `${formatSpeed(transfer.bytesPerSecond)}${left}`;
}

function storageLine(storage: DownloadStorage): string {
  const reserve =
    storage.reserveBytes > 0 ? ` · keeps ${formatBytes(storage.reserveBytes)} clear` : "";
  return `${formatBytes(storage.freeBytes)} free of ${formatBytes(storage.totalBytes)}${reserve}`;
}

function actionLabel(action: TransferAction): string {
  switch (action) {
    case "Pause":
      return "Pause";
    case "Resume":
      return "Resume";
    case "Retry":
      return "Retry";
    case "Reimport":
      return "Retry import";
    case "Cancel":
      return "Cancel download";
    case "Dismiss":
      return "Dismiss failure";
    case "Remove":
      return "Remove from list";
    case "Delete":
      return "Remove and delete files";
  }
}

function transferActionConfirmation(
  transfer: Transfer,
  action: TransferAction,
): TransferConfirmation {
  const title = transfer.title;
  const usenet = transfer.protocol === "Usenet";
  const seeding = transfer.status.label === "Seeding" ? " and stops seeding" : "";

  switch (action) {
    case "Pause":
      return {
        title: "Pause this transfer?",
        message: `${title} will pause in the queue until you resume it.`,
        confirmLabel: "Pause",
        destructive: false,
      };
    case "Resume":
      return {
        title: "Resume this transfer?",
        message: `${title} will resume downloading in the queue.`,
        confirmLabel: "Resume",
        destructive: false,
      };
    case "Retry":
      return {
        title: "Download again?",
        message: usenet
          ? `${title} goes back into the queue. It picks up where it stopped while its partial download is still kept, and starts over otherwise.`
          : `${title} goes back into the queue and picks up where it stopped.`,
        confirmLabel: "Retry",
        destructive: false,
      };
    case "Reimport":
      return {
        title: "Retry the import?",
        message: `${title} keeps seeding while its downloaded files are prepared for the library again. Nothing downloads again.`,
        confirmLabel: "Retry import",
        destructive: false,
      };
    case "Cancel":
      return {
        title: "Cancel this download?",
        message: usenet
          ? `${title} stops. ${KEPT_NOTICE}`
          : `${title} stops and stays in the list. Downloaded pieces are kept, so Retry picks up where it stopped.`,
        confirmLabel: "Cancel download",
        destructive: true,
      };
    case "Dismiss":
      return {
        title: "Dismiss this failure?",
        message: `${title} moves to Finished. ${KEPT_NOTICE}`,
        confirmLabel: "Dismiss",
        destructive: false,
      };
    case "Remove":
      return {
        title: "Remove this torrent?",
        message: `${title} leaves the list${seeding}. Its downloaded files stay on disk.`,
        confirmLabel: "Remove",
        destructive: true,
      };
    case "Delete": {
      const size = transfer.bytesTotal > 0 ? ` (${formatBytes(transfer.bytesTotal)})` : "";
      return {
        title: "Remove and delete files?",
        message: `${title} leaves the list${seeding}, and its downloaded files${size} are deleted from disk. Copies already imported into the library stay.`,
        confirmLabel: "Delete files",
        destructive: true,
      };
    }
  }
}

function queuePauseConfirmation(pausing: boolean): TransferConfirmation {
  if (pausing) {
    return {
      title: "Pause all transfers?",
      message:
        "Active and queued Usenet downloads and torrents will pause until you resume the queue.",
      confirmLabel: "Pause all",
      destructive: false,
    };
  }
  return {
    title: "Resume all transfers?",
    message:
      "Queued and held Usenet downloads and torrents start downloading, unless the schedule or low disk space still holds them. Transfers you paused one by one stay paused.",
    confirmLabel: "Resume all",
    destructive: false,
  };
}

async function executeTransferAction(
  signedIn: SignedInSession,
  transfer: Transfer,
  action: TransferAction,
): Promise<void> {
  const usenet = transfer.protocol === "Usenet";
  switch (action) {
    case "Pause":
      if (usenet) {
        await DownloadsApi.pauseDownload(signedIn.api, transfer.id);
      } else {
        await DownloadsApi.pauseTorrent(signedIn.api, transfer.id);
      }
      return;
    case "Resume":
      if (usenet) {
        await DownloadsApi.resumeDownload(signedIn.api, transfer.id);
      } else {
        await DownloadsApi.resumeTorrent(signedIn.api, transfer.id);
      }
      return;
    case "Retry":
    case "Reimport":
      if (usenet) {
        await DownloadsApi.retryDownload(signedIn.api, transfer.id);
      } else {
        await DownloadsApi.resumeTorrent(signedIn.api, transfer.id);
      }
      return;
    case "Cancel":
    case "Dismiss":
      if (usenet) {
        await DownloadsApi.cancelDownload(signedIn.api, transfer.id);
      } else {
        await DownloadsApi.cancelTorrent(signedIn.api, transfer.id);
      }
      return;
    case "Remove":
      await DownloadsApi.removeTorrent(signedIn.api, transfer.id, false);
      return;
    case "Delete":
      await DownloadsApi.removeTorrent(signedIn.api, transfer.id, true);
      return;
  }
}

function TabChip({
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

function TransferRow({
  transfer,
  serverUrl,
  token,
  defaultFocus,
  onSelect,
}: {
  transfer: Transfer;
  serverUrl: string;
  token: string;
  defaultFocus: boolean;
  onSelect: () => void;
}) {
  const pointer = usePointerFocusHandlers();
  const isAttention = transfer.group === "Attention";
  const figures = liveFigures(transfer);
  const sizeText = transfer.bytesTotal > 0 ? formatBytes(transfer.bytesTotal) : "";
  const rightMeta = figures || sizeText;

  return (
    <button
      type="button"
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      onClick={onSelect}
      className="tv-row-item"
      style={isAttention ? { borderColor: "rgba(255, 69, 58, 0.45)" } : undefined}
      {...pointer}
    >
      <div style={{ display: "flex", alignItems: "center", width: "100%", minWidth: 0 }}>
        {transfer.link ? (
          <div
            style={{
              width: 82,
              height: 120,
              borderRadius: "var(--radius-sm)",
              overflow: "hidden",
              border: "1px solid var(--color-border-strong)",
              background: "var(--color-raised)",
              flexShrink: 0,
              marginRight: 24,
            }}
          >
            <TvImage
              serverUrl={serverUrl}
              token={token}
              src={transfer.link.poster}
              alt={transfer.title}
              pixelWidth={128}
              style={{ width: "100%", height: "100%", objectFit: "cover" }}
            />
          </div>
        ) : (
          <div
            style={{
              width: 82,
              height: 82,
              borderRadius: "var(--radius-sm)",
              border: "1px solid var(--color-border)",
              background: "var(--color-raised)",
              color: "var(--color-muted-foreground)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              fontSize: 18,
              fontWeight: 700,
              letterSpacing: "0.04em",
              flexShrink: 0,
              marginRight: 24,
            }}
          >
            {transfer.protocol === "Usenet" ? "NZB" : "TOR"}
          </div>
        )}

        <div style={{ flex: 1, minWidth: 0 }}>
          <div
            style={{
              fontSize: 27,
              fontWeight: 600,
              whiteSpace: "nowrap",
              overflow: "hidden",
              textOverflow: "ellipsis",
            }}
          >
            {transfer.title}
          </div>

          {transfer.link && transfer.release && transfer.release !== transfer.title ? (
            <div
              style={{
                marginTop: 4,
                fontSize: 19,
                color: "var(--color-faint-foreground)",
                whiteSpace: "nowrap",
                overflow: "hidden",
                textOverflow: "ellipsis",
              }}
            >
              {transfer.release}
            </div>
          ) : null}

          {transfer.percent !== null ? (
            <div style={{ marginTop: 12 }}>
              <TvProgressBar
                percent={transfer.percent}
                tone={transfer.status.live ? "signal" : "primary"}
              />
            </div>
          ) : null}

          <div
            style={{
              marginTop: 12,
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
            }}
          >
            <TvStatusPill status={transfer.status} />
            {rightMeta ? (
              <span
                className="tabular-nums"
                style={{
                  marginLeft: 20,
                  fontSize: 21,
                  color: "var(--color-muted-foreground)",
                  whiteSpace: "nowrap",
                }}
              >
                {rightMeta}
              </span>
            ) : null}
          </div>

          {isAttention && transfer.error ? (
            <div
              style={{
                marginTop: 8,
                fontSize: 20,
                color: "var(--color-destructive)",
                whiteSpace: "nowrap",
                overflow: "hidden",
                textOverflow: "ellipsis",
              }}
            >
              {transfer.error}
            </div>
          ) : null}
        </div>
      </div>
    </button>
  );
}

function TransferActionModal({
  transfer,
  canWrite,
  busy,
  error,
  onOpenLibrary,
  onSelectAction,
  onClose,
}: {
  transfer: Transfer;
  canWrite: boolean;
  busy: boolean;
  error: string | null;
  onOpenLibrary: () => void;
  onSelectAction: (action: TransferAction) => void;
  onClose: () => void;
}) {
  const modalRef = useRef<HTMLDivElement | null>(null);
  const { focusFirstInScope } = useTvFocus();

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
  }, [focusFirstInScope, transfer.key]);

  const canOpenLibrary = Boolean(
    transfer.link &&
      transfer.link.libraryId.trim().length > 0 &&
      (transfer.link.mediaType === "movie" ||
        transfer.link.mediaType === "tv" ||
        transfer.link.mediaType === "series"),
  );
  const actions = canWrite ? transfer.actions : [];

  const statParts: string[] = [];
  if (transfer.bytesTotal > 0) {
    statParts.push(`${formatBytes(transfer.bytesDone)} / ${formatBytes(transfer.bytesTotal)}`);
  }
  const live = liveFigures(transfer);
  if (live) statParts.push(live);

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
      aria-labelledby="tv-transfer-modal-title"
    >
      <div ref={modalRef} className="tv-dialog" data-focus-trap="true">
        <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between" }}>
          <TvStatusPill status={transfer.status} />
          <span style={{ fontSize: 20, color: "var(--color-faint-foreground)", fontWeight: 600 }}>
            {transfer.protocol}
          </span>
        </div>

        <h2 id="tv-transfer-modal-title" className="tv-dialog__title" style={{ marginTop: 16 }}>
          {transfer.title}
        </h2>

        {transfer.release && transfer.release !== transfer.title ? (
          <p
            style={{
              margin: "8px 0 0",
              fontSize: 20,
              color: "var(--color-muted-foreground)",
              wordBreak: "break-word",
            }}
          >
            {transfer.release}
          </p>
        ) : null}

        {statParts.length > 0 ? (
          <p
            className="tabular-nums"
            style={{ margin: "12px 0 0", fontSize: 22, color: "var(--color-foreground)" }}
          >
            {statParts.join(" · ")}
          </p>
        ) : null}

        {transfer.error ? (
          <p style={{ margin: "14px 0 0", fontSize: 22, color: "var(--color-destructive)" }}>
            {transfer.error}
          </p>
        ) : null}

        {error ? (
          <p
            role="alert"
            style={{ margin: "14px 0 0", fontSize: 22, color: "var(--color-destructive)" }}
          >
            {error}
          </p>
        ) : null}

        <div style={{ marginTop: 28, display: "flex", flexDirection: "column" }}>
          {canOpenLibrary ? (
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

          {actions.map((act) => {
            const destructive = act === "Cancel" || act === "Remove" || act === "Delete";
            return (
              <div key={act} style={{ marginBottom: 14 }}>
                <TvButton
                  label={actionLabel(act)}
                  variant={destructive ? "destructive" : "secondary"}
                  defaultFocus={takeDefaultFocus()}
                  disabled={busy}
                  onClick={() => onSelectAction(act)}
                />
              </div>
            );
          })}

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

export function DownloadsScreen(props: {
  signedIn: Extract<SessionState, { status: "signedIn" }>;
  session: SessionManager;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
}): JSX.Element {
  const { signedIn, session, onOpenMovie, onOpenSeries } = props;

  const hasReadAccess =
    signedIn.user === null ||
    signedIn.user.permissions.includes(Permissions.DOWNLOADS_READ) ||
    session.can(Permissions.DOWNLOADS_READ);
  const canWrite =
    session.can(Permissions.DOWNLOADS_WRITE) ||
    signedIn.user?.permissions.includes(Permissions.DOWNLOADS_WRITE) === true;

  const [usenetJobs, setUsenetJobs] = useState<DownloadJob[]>([]);
  const [torrentJobs, setTorrentJobs] = useState<TorrentJob[]>([]);
  const [policy, setPolicy] = useState<TransferPolicy | null>(null);
  const [storage, setStorage] = useState<DownloadStorage | null>(null);

  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [forbidden, setForbidden] = useState(false);
  const [torrentsWarning, setTorrentsWarning] = useState<string | null>(null);

  const [selectedTab, setSelectedTab] = useState<DownloadsTab>("queue");
  const [selectedTransferKey, setSelectedTransferKey] = useState<string | null>(null);
  const [pendingConfirm, setPendingConfirm] = useState<PendingTransferConfirm | null>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);

  const [pendingQueuePause, setPendingQueuePause] = useState<boolean | null>(null);
  const [queuePauseBusy, setQueuePauseBusy] = useState(false);
  const [queuePauseError, setQueuePauseError] = useState<string | null>(null);

  const [sseConnected, setSseConnected] = useState(session.sseConnected);

  const usenetRef = useRef<DownloadJob[]>([]);
  const torrentsRef = useRef<TorrentJob[]>([]);
  const mountedRef = useRef(true);
  const fetchInFlightRef = useRef(false);
  const reloadPendingRef = useRef(false);
  const activeAbortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      activeAbortRef.current?.abort();
    };
  }, []);

  const fetchAll = useCallback(async () => {
    if (!hasReadAccess) {
      setLoading(false);
      return;
    }
    if (fetchInFlightRef.current) {
      reloadPendingRef.current = true;
      return;
    }

    fetchInFlightRef.current = true;
    reloadPendingRef.current = false;

    const controller = new AbortController();
    activeAbortRef.current = controller;

    try {
      const [usenetRes, torrentsRes, policyRes, storageRes] = await Promise.allSettled([
        DownloadsApi.listDownloads(signedIn.api, DownloadsApi.HISTORY_LIMIT, controller.signal),
        DownloadsApi.listTorrents(signedIn.api, controller.signal),
        DownloadsApi.getPolicy(signedIn.api, controller.signal),
        DownloadsApi.getStorage(signedIn.api.withoutAuthCallback(), controller.signal),
      ]);

      if (!mountedRef.current || controller.signal.aborted) return;

      if (usenetRes.status === "rejected" && isAbortError(usenetRes.reason)) return;
      if (torrentsRes.status === "rejected" && isAbortError(torrentsRes.reason)) return;

      if (
        usenetRes.status === "rejected" &&
        usenetRes.reason instanceof ApiError &&
        usenetRes.reason.kind === "Forbidden"
      ) {
        setForbidden(true);
        setLoadError(null);
        setLoading(false);
        return;
      }

      setForbidden(false);

      if (usenetRes.status === "fulfilled") {
        usenetRef.current = usenetRes.value;
        setUsenetJobs(usenetRes.value);
        setLoadError(null);
      } else {
        setLoadError(describeError(usenetRes.reason));
      }

      if (torrentsRes.status === "fulfilled") {
        torrentsRef.current = torrentsRes.value;
        setTorrentJobs(torrentsRes.value);
        setTorrentsWarning(null);
      } else if (usenetRes.status === "fulfilled") {
        setTorrentsWarning(describeError(torrentsRes.reason));
      }

      if (policyRes.status === "fulfilled") {
        setPolicy(policyRes.value);
      }
      if (storageRes.status === "fulfilled") {
        setStorage(storageRes.value);
      }
      setLoading(false);
    } finally {
      if (activeAbortRef.current === controller) {
        activeAbortRef.current = null;
      }
      fetchInFlightRef.current = false;
      if (mountedRef.current && reloadPendingRef.current) {
        reloadPendingRef.current = false;
        void fetchAll();
      }
    }
  }, [hasReadAccess, signedIn.api]);

  useEffect(() => {
    activeAbortRef.current?.abort();
    fetchInFlightRef.current = false;
    reloadPendingRef.current = false;
    usenetRef.current = [];
    torrentsRef.current = [];
    setUsenetJobs([]);
    setTorrentJobs([]);
    setPolicy(null);
    setStorage(null);
    setLoading(true);
    setLoadError(null);
    setForbidden(false);
    setTorrentsWarning(null);
    setSelectedTransferKey(null);
    setPendingConfirm(null);
    setPendingQueuePause(null);
    void fetchAll();
  }, [fetchAll, signedIn.connection.serverUrl, signedIn.connection.token]);

  useEffect(() => {
    const unsubSse = session.subscribeSse(setSseConnected);
    setSseConnected(session.sseConnected);

    const handleEvent = (event: ServerEvent) => {
      if (event.type === "progress") {
        const progress = event.transfer;
        let patched = false;
        if (progress.topic === "downloads" || progress.topic === "usenet") {
          const next = patchDownloadJobs(usenetRef.current, progress);
          if (next !== null) {
            usenetRef.current = next;
            setUsenetJobs(next);
            patched = true;
          }
        } else if (progress.topic === "torrents" || progress.topic === "torrent") {
          const next = patchTorrentJobs(torrentsRef.current, progress);
          if (next !== null) {
            torrentsRef.current = next;
            setTorrentJobs(next);
            patched = true;
          }
        } else {
          const nextDownloads = patchDownloadJobs(usenetRef.current, progress);
          if (nextDownloads !== null) {
            usenetRef.current = nextDownloads;
            setUsenetJobs(nextDownloads);
            patched = true;
          } else {
            const nextTorrents = patchTorrentJobs(torrentsRef.current, progress);
            if (nextTorrents !== null) {
              torrentsRef.current = nextTorrents;
              setTorrentJobs(nextTorrents);
              patched = true;
            }
          }
        }
        if (!patched) {
          void fetchAll();
        }
        return;
      }

      if (
        event.type === "resync" ||
        (event.type === "topicChanged" &&
          (event.topic === "downloads" || event.topic === "torrents"))
      ) {
        void fetchAll();
      }
    };

    const unsubEvents = session.subscribeEvents(handleEvent);
    return () => {
      unsubSse();
      unsubEvents();
    };
  }, [fetchAll, session]);

  // 10s polling fallback when SSE stream is disconnected.
  useEffect(() => {
    if (!hasReadAccess || sseConnected) return;
    const id = window.setInterval(() => {
      void fetchAll();
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(id);
  }, [fetchAll, hasReadAccess, sseConnected]);

  const effective = policy?.effective ?? null;
  const queue = useMemo(
    () => buildQueue(usenetJobs, torrentJobs, effective?.paused === true),
    [effective?.paused, torrentJobs, usenetJobs],
  );
  const totalSpeed = useMemo(
    () => queue.active.reduce((sum, item) => sum + item.bytesPerSecond, 0),
    [queue.active],
  );
  const allTransfers = useMemo(
    () => [...queue.attention, ...queue.active, ...queue.finished],
    [queue],
  );
  const selectedTransfer = useMemo(
    () =>
      selectedTransferKey
        ? allTransfers.find((item) => item.key === selectedTransferKey) ?? null
        : null,
    [allTransfers, selectedTransferKey],
  );

  if (!hasReadAccess || forbidden) {
    return (
      <div>
        <div className="tv-page-header">
          <h1 className="tv-page-title">Downloads</h1>
        </div>
        <TvStatePanel
          title="You don't have access to downloads"
          message="Ask an administrator to add downloads to your role."
        />
      </div>
    );
  }

  const serverUrl = signedIn.connection.serverUrl;
  const token = signedIn.connection.token;
  const configPaused = policy?.config.paused === true;
  const isPaused = configPaused || effective?.paused === true;
  const canControlQueue = canWrite && policy !== null;

  const bannerHeadline = isPaused
    ? "Paused"
    : totalSpeed > 0
      ? formatSpeed(totalSpeed)
      : "Idle";
  const bannerDetail = isPaused
    ? "Usenet and torrents wait until you resume"
    : queue.active.length > 0
      ? `${queue.active.length} active ${queue.active.length === 1 ? "transfer" : "transfers"}`
      : "Nothing is moving right now";

  const storagePercent =
    storage && storage.totalBytes > 0
      ? Math.max(
          0,
          Math.min(100, ((storage.totalBytes - storage.freeBytes) / storage.totalBytes) * 100),
        )
      : null;
  const storageTight =
    storage !== null && storagePercent !== null
      ? storage.reserveBytes > 0
        ? storage.freeBytes <= storage.reserveBytes * 1.5
        : storagePercent > 90
      : false;

  const queuePauseSpec =
    pendingQueuePause !== null ? queuePauseConfirmation(pendingQueuePause) : null;

  const handleConfirmQueuePause = () => {
    if (queuePauseBusy || pendingQueuePause === null) return;
    const pausing = pendingQueuePause;
    setQueuePauseBusy(true);
    setQueuePauseError(null);

    const request = pausing
      ? DownloadsApi.pauseAll(signedIn.api)
      : DownloadsApi.resumeAll(signedIn.api);

    void request
      .then((nextPolicy) => {
        setPolicy(nextPolicy);
        setPendingQueuePause(null);
        void fetchAll();
      })
      .catch((err: unknown) => {
        setPendingQueuePause(null);
        setQueuePauseError(describeError(err));
      })
      .finally(() => {
        setQueuePauseBusy(false);
      });
  };

  const handleConfirmTransferAction = () => {
    if (actionBusy || !pendingConfirm) return;
    const { transfer, action } = pendingConfirm;
    setActionBusy(true);
    setActionError(null);

    void executeTransferAction(signedIn, transfer, action)
      .then(() => {
        setPendingConfirm(null);
        setSelectedTransferKey(null);
        void fetchAll();
      })
      .catch((err: unknown) => {
        setPendingConfirm(null);
        setActionError(describeError(err));
      })
      .finally(() => {
        setActionBusy(false);
      });
  };

  return (
    <div>
      <div className="tv-page-header">
        <h1 className="tv-page-title">Downloads</h1>
      </div>

      {loading ? (
        <TvStatePanel
          tone="loading"
          title="Loading downloads…"
          message="Fetching Usenet queue, torrents, and storage status."
        />
      ) : loadError !== null && allTransfers.length === 0 ? (
        <TvStatePanel
          tone="error"
          title="Could not load downloads"
          message={loadError}
          actionLabel="Try again"
          onAction={() => {
            setLoading(true);
            setLoadError(null);
            void fetchAll();
          }}
        />
      ) : (
        <>
          {torrentsWarning ? (
            <div
              className="tv-panel"
              style={{ borderColor: "rgba(255, 159, 10, 0.45)", padding: "22px 30px" }}
            >
              <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-signal)" }}>
                Torrents could not be loaded
              </div>
              <div style={{ marginTop: 6, fontSize: 21, color: "var(--color-muted-foreground)" }}>
                {torrentsWarning}
              </div>
            </div>
          ) : null}

          {effective?.paused ? (
            <div
              className="tv-panel"
              style={{ borderColor: "rgba(255, 159, 10, 0.45)", padding: "22px 30px" }}
            >
              <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-signal)" }}>
                {effective.held ? "Waiting for disk space" : "Transfers are paused"}
              </div>
              {effective.reason.trim().length > 0 ? (
                <div style={{ marginTop: 6, fontSize: 21, color: "var(--color-muted-foreground)" }}>
                  {effective.reason}
                </div>
              ) : null}
            </div>
          ) : null}

          {queuePauseError ? (
            <div
              className="tv-panel"
              role="alert"
              style={{ borderColor: "rgba(255, 69, 58, 0.45)", padding: "22px 30px" }}
            >
              <div style={{ fontSize: 24, fontWeight: 700, color: "var(--color-destructive)" }}>
                Could not update queue state
              </div>
              <div style={{ marginTop: 6, fontSize: 21, color: "var(--color-muted-foreground)" }}>
                {queuePauseError}
              </div>
            </div>
          ) : null}

          <div className="tv-panel">
            <div
              style={{
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
              }}
            >
              <div style={{ minWidth: 0, flex: 1, marginRight: 24 }}>
                <div
                  className="tabular-nums"
                  style={{
                    fontSize: 40,
                    fontWeight: 700,
                    color: isPaused ? "var(--color-signal)" : "var(--color-foreground)",
                  }}
                >
                  {bannerHeadline}
                </div>
                <div
                  className="tabular-nums"
                  style={{
                    marginTop: 6,
                    fontSize: 22,
                    color: "var(--color-muted-foreground)",
                  }}
                >
                  {bannerDetail}
                </div>
              </div>

              {canControlQueue ? (
                <TvButton
                  label={configPaused ? "Resume all" : "Pause all"}
                  variant={configPaused ? "primary" : "secondary"}
                  disabled={queuePauseBusy}
                  onClick={() => {
                    setQueuePauseError(null);
                    setPendingQueuePause(!configPaused);
                  }}
                />
              ) : null}
            </div>

            {storage && storagePercent !== null ? (
              <div style={{ marginTop: 24 }}>
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 10,
                  }}
                >
                  <span
                    className="tabular-nums"
                    style={{ fontSize: 21, color: "var(--color-muted-foreground)" }}
                  >
                    {storageLine(storage)}
                  </span>
                  <span
                    className="tabular-nums"
                    style={{
                      marginLeft: 20,
                      fontSize: 20,
                      fontWeight: 600,
                      color: storageTight ? "var(--color-signal)" : "var(--color-faint-foreground)",
                    }}
                  >
                    {Math.round(storagePercent)}% used
                  </span>
                </div>
                <TvProgressBar
                  percent={storagePercent}
                  tone={storageTight ? "signal" : "primary"}
                />
              </div>
            ) : null}
          </div>

          <div className="tv-chip-row">
            <TabChip
              label={`Queue (${queue.active.length + queue.attention.length})`}
              active={selectedTab === "queue"}
              onClick={() => setSelectedTab("queue")}
            />
            <TabChip
              label={`Finished (${queue.finished.length})`}
              active={selectedTab === "finished"}
              onClick={() => setSelectedTab("finished")}
            />
          </div>

          {selectedTab === "queue" ? (
            queue.attention.length === 0 && queue.active.length === 0 ? (
              <TvStatePanel
                title="Nothing downloading"
                message="Releases grabbed for a movie, series, or album appear here with live progress."
              />
            ) : (
              <div>
                {queue.attention.length > 0 ? (
                  <section style={{ marginBottom: 32 }}>
                    <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
                      Needs attention
                    </h2>
                    {queue.attention.map((transfer, idx) => (
                      <TransferRow
                        key={transfer.key}
                        transfer={transfer}
                        serverUrl={serverUrl}
                        token={token}
                        defaultFocus={idx === 0}
                        onSelect={() => {
                          setActionError(null);
                          setSelectedTransferKey(transfer.key);
                        }}
                      />
                    ))}
                  </section>
                ) : null}

                {queue.active.length > 0 ? (
                  <section>
                    {queue.attention.length > 0 ? (
                      <h2 className="tv-rail__title" style={{ marginBottom: 18 }}>
                        In progress
                      </h2>
                    ) : null}
                    {queue.active.map((transfer, idx) => (
                      <TransferRow
                        key={transfer.key}
                        transfer={transfer}
                        serverUrl={serverUrl}
                        token={token}
                        defaultFocus={queue.attention.length === 0 && idx === 0}
                        onSelect={() => {
                          setActionError(null);
                          setSelectedTransferKey(transfer.key);
                        }}
                      />
                    ))}
                  </section>
                ) : null}
              </div>
            )
          ) : queue.finished.length === 0 ? (
            <TvStatePanel
              title="Nothing finished yet"
              message="Completed and cancelled transfers appear here."
            />
          ) : (
            <div>
              {queue.finished.map((transfer, idx) => (
                <TransferRow
                  key={transfer.key}
                  transfer={transfer}
                  serverUrl={serverUrl}
                  token={token}
                  defaultFocus={idx === 0}
                  onSelect={() => {
                    setActionError(null);
                    setSelectedTransferKey(transfer.key);
                  }}
                />
              ))}
              {queue.finished.length >= DownloadsApi.HISTORY_LIMIT ? (
                <p
                  className="tabular-nums"
                  style={{
                    marginTop: 12,
                    fontSize: 20,
                    color: "var(--color-faint-foreground)",
                  }}
                >
                  Showing the latest {DownloadsApi.HISTORY_LIMIT} finished transfers.
                </p>
              ) : null}
            </div>
          )}
        </>
      )}

      {selectedTransfer && !pendingConfirm ? (
        <TransferActionModal
          transfer={selectedTransfer}
          canWrite={canWrite}
          busy={actionBusy}
          error={actionError}
          onOpenLibrary={() => {
            const link = selectedTransfer.link;
            setSelectedTransferKey(null);
            if (link && link.libraryId.trim().length > 0) {
              if (link.mediaType === "movie") {
                onOpenMovie(link.libraryId);
              } else if (link.mediaType === "tv" || link.mediaType === "series") {
                onOpenSeries(link.libraryId);
              }
            }
          }}
          onSelectAction={(action) => {
            setActionError(null);
            setPendingConfirm({
              transfer: selectedTransfer,
              action,
              confirmation: transferActionConfirmation(selectedTransfer, action),
            });
          }}
          onClose={() => {
            if (!actionBusy) {
              setActionError(null);
              setSelectedTransferKey(null);
            }
          }}
        />
      ) : null}

      {queuePauseSpec ? (
        <TvConfirmDialog
          open={pendingQueuePause !== null}
          title={queuePauseSpec.title}
          message={queuePauseSpec.message}
          confirmLabel={queuePauseBusy ? "Updating…" : queuePauseSpec.confirmLabel}
          destructive={queuePauseSpec.destructive}
          onConfirm={handleConfirmQueuePause}
          onCancel={() => {
            if (!queuePauseBusy) {
              setPendingQueuePause(null);
            }
          }}
        />
      ) : null}

      {pendingConfirm ? (
        <TvConfirmDialog
          open={Boolean(pendingConfirm)}
          title={pendingConfirm.confirmation.title}
          message={pendingConfirm.confirmation.message}
          confirmLabel={actionBusy ? "Working…" : pendingConfirm.confirmation.confirmLabel}
          destructive={pendingConfirm.confirmation.destructive}
          onConfirm={handleConfirmTransferAction}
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
