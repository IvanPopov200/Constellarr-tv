// Shared 10-foot Compose-for-TV-equivalent primitives mirrored from core/ui/TvPrimitives.kt.

import { useEffect, useRef, type ReactNode } from "react";
import { avatarInitials, type StatusModel } from "../api/formatters";
import { useBackHandler, usePointerFocusHandlers, useTvFocus } from "./focus";
import { TvImage } from "./TvImage";

interface TvButtonProps {
  label: string;
  onClick: () => void;
  variant?: "primary" | "secondary" | "destructive" | "ghost";
  disabled?: boolean;
  defaultFocus?: boolean;
  className?: string;
  icon?: ReactNode;
}

export function TvButton({
  label,
  onClick,
  variant = "secondary",
  disabled = false,
  defaultFocus = false,
  className = "",
  icon,
}: TvButtonProps) {
  const pointer = usePointerFocusHandlers();
  return (
    <button
      type="button"
      data-focusable={disabled ? undefined : "true"}
      data-focus-default={defaultFocus ? "true" : undefined}
      disabled={disabled}
      onClick={onClick}
      className={`tv-btn tv-btn--${variant} ${className}`}
      {...pointer}
    >
      {icon ? <span className="tv-btn__icon">{icon}</span> : null}
      <span>{label}</span>
    </button>
  );
}

export function TvStatusPill({ status }: { status: StatusModel }) {
  return (
    <span className={`tv-pill tv-pill--${status.tone}`}>
      {status.live ? <span className="tv-pill__dot" aria-hidden="true" /> : null}
      <span className="tabular-nums">{status.label}</span>
    </span>
  );
}

export function TvProgressBar({
  percent,
  tone = "signal",
}: {
  percent: number;
  tone?: "signal" | "primary";
}) {
  const clamped = Math.max(0, Math.min(100, Number.isFinite(percent) ? percent : 0));
  return (
    <div className="tv-progress" role="progressbar" aria-valuenow={Math.round(clamped)} aria-valuemin={0} aria-valuemax={100}>
      <div className={`tv-progress__fill tv-progress__fill--${tone}`} style={{ width: `${clamped}%` }} />
    </div>
  );
}

export function TvAvatar({
  name,
  size = 48,
}: {
  name: string;
  size?: number;
}) {
  return (
    <div
      className="tv-avatar"
      style={{ width: size, height: size, fontSize: Math.round(size * 0.38) }}
      aria-hidden="true"
    >
      {avatarInitials(name)}
    </div>
  );
}

interface TvPosterCardProps {
  exploreKey?: string;
  title: string;
  subtitle?: string | null;
  serverUrl: string;
  token: string;
  posterUrl?: string | null;
  status?: StatusModel | null;
  progress?: number | null;
  badge?: string | null;
  defaultFocus?: boolean;
  onClick: () => void;
  onFocus?: () => void;
}

export function TvPosterCard({
  exploreKey,
  title,
  subtitle,
  serverUrl,
  token,
  posterUrl,
  status,
  progress,
  badge,
  defaultFocus = false,
  onClick,
  onFocus,
}: TvPosterCardProps) {
  const pointer = usePointerFocusHandlers(onFocus);
  return (
    <button
      type="button"
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      onClick={onClick}
      data-explore-key={exploreKey}
      className="tv-poster-card"
      {...pointer}
    >
      <div className="tv-poster-card__art">
        <TvImage
          serverUrl={serverUrl}
          token={token}
          src={posterUrl}
          alt={title}
          pixelWidth={320}
          className="tv-poster-card__img"
        />
        {badge ? <span className="tv-poster-card__badge">{badge}</span> : null}
        {status ? (
          <div className="tv-poster-card__status">
            <TvStatusPill status={status} />
          </div>
        ) : null}
        {progress != null && progress > 0 ? (
          <div className="tv-poster-card__progress">
            <TvProgressBar percent={progress} />
          </div>
        ) : null}
      </div>
      <div className="tv-poster-card__meta">
        <div className="tv-poster-card__title">{title}</div>
        {subtitle ? <div className="tv-poster-card__subtitle tabular-nums">{subtitle}</div> : null}
      </div>
    </button>
  );
}

interface TvWatchCardProps {
  title: string;
  subtitle?: string | null;
  detail?: string | null;
  serverUrl: string;
  token: string;
  imageUrl?: string | null;
  progress?: number | null;
  defaultFocus?: boolean;
  onClick: () => void;
  onFocus?: () => void;
}

export function TvWatchCard({
  title,
  subtitle,
  detail,
  serverUrl,
  token,
  imageUrl,
  progress,
  defaultFocus = false,
  onClick,
  onFocus,
}: TvWatchCardProps) {
  const pointer = usePointerFocusHandlers(onFocus);
  return (
    <button
      type="button"
      data-focusable="true"
      data-focus-default={defaultFocus ? "true" : undefined}
      onClick={onClick}
      className="tv-watch-card"
      {...pointer}
    >
      <div className="tv-watch-card__art">
        <TvImage
          serverUrl={serverUrl}
          token={token}
          src={imageUrl}
          alt={title}
          pixelWidth={480}
          className="tv-watch-card__img"
        />
        {progress != null && progress > 0 ? (
          <div className="tv-watch-card__progress">
            <TvProgressBar percent={progress} />
          </div>
        ) : null}
      </div>
      <div className="tv-watch-card__meta">
        <div className="tv-watch-card__title">{title}</div>
        {subtitle ? <div className="tv-watch-card__subtitle tabular-nums">{subtitle}</div> : null}
        {detail ? <div className="tv-watch-card__detail tabular-nums">{detail}</div> : null}
      </div>
    </button>
  );
}

export function TvMediaRail({
  title,
  actionLabel,
  onAction,
  children,
}: {
  title: string;
  actionLabel?: string;
  onAction?: () => void;
  children: ReactNode;
}) {
  return (
    <section className="tv-rail">
      <div className="tv-rail__header">
        <h2 className="tv-rail__title">{title}</h2>
        {actionLabel && onAction ? (
          <TvButton label={actionLabel} variant="ghost" onClick={onAction} />
        ) : null}
      </div>
      <div className="tv-rail__track">{children}</div>
    </section>
  );
}

export function TvHeroBanner({
  eyebrow,
  title,
  subtitle,
  overview,
  serverUrl,
  token,
  backdropUrl,
  primaryAction,
  secondaryAction,
}: {
  eyebrow?: string | null;
  title: string;
  subtitle?: string | null;
  overview?: string | null;
  serverUrl: string;
  token: string;
  backdropUrl?: string | null;
  primaryAction?: { label: string; onClick: () => void; defaultFocus?: boolean };
  secondaryAction?: { label: string; onClick: () => void };
}) {
  return (
    <section className="tv-hero">
      <div className="tv-hero__backdrop">
        <TvImage
          serverUrl={serverUrl}
          token={token}
          src={backdropUrl}
          alt={title}
          pixelWidth={1280}
          className="tv-hero__img"
        />
        <div className="tv-hero__scrim" />
      </div>
      <div className="tv-hero__content">
        {eyebrow ? <div className="tv-hero__eyebrow">{eyebrow}</div> : null}
        <h1 className="tv-hero__title">{title}</h1>
        {subtitle ? <div className="tv-hero__subtitle tabular-nums">{subtitle}</div> : null}
        {overview ? <p className="tv-hero__overview">{overview}</p> : null}
        <div className="tv-hero__actions">
          {primaryAction ? (
            <TvButton
              label={primaryAction.label}
              variant="primary"
              defaultFocus={primaryAction.defaultFocus}
              onClick={primaryAction.onClick}
            />
          ) : null}
          {secondaryAction ? (
            <TvButton
              label={secondaryAction.label}
              variant="secondary"
              onClick={secondaryAction.onClick}
            />
          ) : null}
        </div>
      </div>
    </section>
  );
}

export function TvStatePanel({
  title,
  message,
  tone = "neutral",
  actionLabel,
  onAction,
}: {
  title: string;
  message?: string | null;
  tone?: "neutral" | "error" | "loading";
  actionLabel?: string;
  onAction?: () => void;
}) {
  return (
    <div className={`tv-state-panel tv-state-panel--${tone}`} role="status">
      {tone === "loading" ? <div className="tv-spinner" aria-hidden="true" /> : null}
      <h2 className="tv-state-panel__title">{title}</h2>
      {message ? <p className="tv-state-panel__message">{message}</p> : null}
      {actionLabel && onAction ? (
        <div className="tv-state-panel__actions">
          <TvButton label={actionLabel} variant="primary" defaultFocus onClick={onAction} />
        </div>
      ) : null}
    </div>
  );
}

export function TvConfirmDialog({
  open,
  title,
  message,
  confirmLabel,
  cancelLabel = "Cancel",
  destructive = false,
  onConfirm,
  onCancel,
}: {
  open: boolean;
  title: string;
  message: string;
  confirmLabel: string;
  cancelLabel?: string;
  destructive?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  const modalRef = useRef<HTMLDivElement | null>(null);
  const { focusFirstInScope } = useTvFocus();

  useBackHandler(() => {
    if (!open) return false;
    onCancel();
    return true;
  }, open);

  useEffect(() => {
    if (!open) return;
    const prev = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const id = window.requestAnimationFrame(() => {
      focusFirstInScope(modalRef.current);
    });
    return () => {
      window.cancelAnimationFrame(id);
      prev?.focus({ preventScroll: true });
    };
  }, [focusFirstInScope, open]);

  if (!open) return null;

  return (
    <div className="tv-dialog-backdrop" role="dialog" aria-modal="true" aria-labelledby="tv-confirm-title">
      <div ref={modalRef} className="tv-dialog" data-focus-trap="true">
        <h2 id="tv-confirm-title" className="tv-dialog__title">{title}</h2>
        <p className="tv-dialog__message">{message}</p>
        <div className="tv-dialog__actions">
          <TvButton label={cancelLabel} variant="secondary" defaultFocus onClick={onCancel} />
          <TvButton
            label={confirmLabel}
            variant={destructive ? "destructive" : "primary"}
            onClick={onConfirm}
          />
        </div>
      </div>
    </div>
  );
}
