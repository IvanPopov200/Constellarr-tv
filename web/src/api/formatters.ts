// Ported from app/src/main/java/app/constellarr/tv/core/ui/Formatters.kt & StatusModel.kt.

export const UNKNOWN_VALUE = "—";

const BYTE_UNITS = ["B", "KB", "MB", "GB", "TB", "PB"] as const;
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"] as const;
const ISO_DATE_REGEX = /^(\d{4})(?:-(\d{2})(?:-(\d{2})(T.+)?)?)?$/;

function formatByteCount(bytes: number): string {
  const unitIndex =
    bytes < 1 ? 0 : Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), BYTE_UNITS.length - 1);
  const value = bytes / Math.pow(1024, unitIndex);
  const formatted = value >= 10 || unitIndex === 0 ? String(Math.round(value)) : value.toFixed(1);
  return `${formatted} ${BYTE_UNITS[unitIndex]}`;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return UNKNOWN_VALUE;
  return formatByteCount(bytes);
}

export function formatSpeed(bytesPerSecond: number): string {
  if (!Number.isFinite(bytesPerSecond) || bytesPerSecond < 0) return UNKNOWN_VALUE;
  return `${formatByteCount(bytesPerSecond)}/s`;
}

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return UNKNOWN_VALUE;
  if (seconds === 0) return "0m";
  const totalSeconds = Math.round(seconds);
  if (totalSeconds < 60) return "< 1m";
  const totalMinutes = Math.floor(totalSeconds / 60);
  const hours = Math.floor(totalMinutes / 60);
  const minutes = totalMinutes % 60;
  if (hours > 0 && minutes > 0) return `${hours}h ${minutes}m`;
  if (hours > 0) return `${hours}h`;
  return `${minutes}m`;
}

export function formatClock(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return UNKNOWN_VALUE;
  const totalSeconds = Math.floor(seconds);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const secs = totalSeconds % 60;
  const pad2 = (n: number) => String(n).padStart(2, "0");
  return hours > 0 ? `${hours}:${pad2(minutes)}:${pad2(secs)}` : `${minutes}:${pad2(secs)}`;
}

export function formatEpisodeCode(season?: number | null, episode?: number | null): string {
  const parts: string[] = [];
  if (season != null && season >= 0) parts.push(`S${String(season).padStart(2, "0")}`);
  if (episode != null && episode >= 0) parts.push(`E${String(episode).padStart(2, "0")}`);
  return parts.join("");
}

export function parseIsoDate(iso: string | null | undefined): Date | null {
  const trimmed = iso?.trim() ?? "";
  if (trimmed.length === 0) return null;
  const match = ISO_DATE_REGEX.exec(trimmed);
  if (!match) return null;
  const year = Number(match[1]);
  // Reject Go's zero time (year 0001).
  if (!Number.isInteger(year) || year < 1000) return null;
  const month = match[2] ? Number(match[2]) : 1;
  const day = match[3] ? Number(match[3]) : 1;
  const check = new Date(year, month - 1, day);
  if (check.getFullYear() !== year || check.getMonth() !== month - 1 || check.getDate() !== day) {
    return null;
  }
  const hasTime = Boolean(match[4]);
  if (!hasTime) {
    return check;
  }
  const parsed = new Date(trimmed);
  return Number.isNaN(parsed.getTime()) ? null : parsed;
}

export function formatDate(iso: string, now: Date = new Date()): string {
  const date = parseIsoDate(iso);
  if (!date) return UNKNOWN_VALUE;
  const month = MONTHS[date.getMonth()] ?? "";
  if (date.getFullYear() === now.getFullYear()) {
    return `${date.getDate()} ${month}`;
  }
  return `${date.getDate()} ${month} ${date.getFullYear()}`;
}

export function formatRelativeOrDate(iso: string, now: Date = new Date()): string {
  const date = parseIsoDate(iso);
  if (!date) return UNKNOWN_VALUE;
  const diffSeconds = Math.trunc((date.getTime() - now.getTime()) / 1000);
  const minutes = Math.round(Math.abs(diffSeconds) / 60);
  if (minutes < 1) return "just now";
  const hours = Math.round(minutes / 60);
  const days = Math.round(hours / 24);
  let amount: string;
  if (minutes < 60) {
    amount = `${minutes}m`;
  } else if (hours < 24) {
    amount = `${hours}h`;
  } else if (days <= 30) {
    amount = `${days}d`;
  } else {
    return formatDate(iso, now);
  }
  return diffSeconds < 0 ? `${amount} ago` : `in ${amount}`;
}

export type StatusTone = "neutral" | "signal" | "success" | "destructive" | "info" | "faint";

export interface StatusModel {
  label: string;
  tone: StatusTone;
  live?: boolean;
}

export function statusForLibraryWord(
  status: string | null | undefined,
  options: { progress?: number | null; error?: string | null; releaseDate?: string | null } = {},
): StatusModel | null {
  const raw = status?.trim() ?? "";
  if (!raw) return null;
  const normalized = raw.toLowerCase().replace(/[-\s]+/g, "_");
  switch (normalized) {
    case "downloaded":
    case "available":
    case "complete":
    case "completed":
    case "ended_with_file":
      return { label: "Downloaded", tone: "neutral" };
    case "missing":
    case "wanted":
      return { label: "Missing", tone: "signal" };
    case "coming_soon":
    case "comingsoon":
    case "upcoming":
    case "announced":
    case "tba": {
      const formatted = options.releaseDate ? formatDate(options.releaseDate) : null;
      return {
        label: formatted && formatted !== UNKNOWN_VALUE ? `Coming soon · ${formatted}` : "Coming soon",
        tone: "neutral",
      };
    }
    case "downloading":
    case "active": {
      const pct = options.progress;
      const label =
        pct != null && Number.isFinite(pct)
          ? `Downloading ${Math.floor(Math.max(0, Math.min(100, pct)))}%`
          : "Downloading";
      return { label, tone: "signal", live: true };
    }
    case "importing":
    case "unpacking":
    case "verifying":
    case "post_processing":
    case "postprocessing":
    case "extracting":
      return { label: "Importing", tone: "signal", live: true };
    case "queued":
    case "pending":
    case "waiting":
      return { label: "Queued", tone: "neutral" };
    case "paused":
      return { label: "Paused", tone: "neutral" };
    case "upgrade_wanted":
    case "upgradewanted":
    case "upgrade":
      return { label: "Upgrade wanted", tone: "info" };
    case "unmonitored":
      return { label: "Unmonitored", tone: "faint" };
    case "failed":
    case "import_failed":
    case "error": {
      const reason = options.error?.trim();
      return { label: reason ? `Failed — ${reason}` : "Failed", tone: "destructive" };
    }
    default: {
      const readable = raw.replace(/_/g, " ");
      return { label: readable.charAt(0).toUpperCase() + readable.slice(1), tone: "neutral" };
    }
  }
}

export function avatarInitials(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) return "?";
  if (parts.length === 1) return (parts[0] ?? "").slice(0, 2).toUpperCase();
  return `${(parts[0] ?? "").charAt(0)}${(parts[parts.length - 1] ?? "").charAt(0)}`.toUpperCase();
}
