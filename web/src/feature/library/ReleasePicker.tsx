import { useEffect, useRef, useState } from "react";
import { formatBytes, MovieReleasesApi, TvReleasesApi, type ApiClient, type Release, type SearchResults, type TvTarget } from "../../api";
import { useBackHandler, useTvFocus } from "../../ui/focus";
import { TvButton, TvConfirmDialog } from "../../ui/TvPrimitives";

export function ReleasePicker({ client, id, label, target, onGrabbed, onClose }: {
  client: ApiClient;
  id: string;
  label: string;
  target?: TvTarget;
  onGrabbed?: () => void;
  onClose: () => void;
}) {
  const panel = useRef<HTMLDivElement>(null);
  const { focusFirstInScope } = useTvFocus();
  const [result, setResult] = useState<SearchResults<Release> | null>(null);
  const [selected, setSelected] = useState<Release | null>(null);
  const [error, setError] = useState("");
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);
  useBackHandler(() => {
    if (!busy) onClose();
    return true;
  }, !selected);

  useEffect(() => {
    const previous = document.activeElement;
    focusFirstInScope(panel.current);
    return () => { if (previous instanceof HTMLElement) previous.focus(); };
  }, [focusFirstInScope, done]);

  useEffect(() => {
    let active = true;
    setError("");
    setResult(null);
    const search = target ? TvReleasesApi.searchReleases(client, id, target) : MovieReleasesApi.searchReleases(client, id);
    void search.then(
      (data) => { if (active) setResult(data); },
      (err: Error) => { if (active) setError(err.message); },
    );
    return () => { active = false; };
  }, [client, id, target, attempt]);

  async function grab() {
    if (busy || !selected || (!selected.decision.allowed && !selected.overridable)) return;
    setBusy(true);
    setError("");
    try {
      if (target) await TvReleasesApi.grabRelease(client, id, target, selected);
      else await MovieReleasesApi.grabRelease(client, id, selected);
      setDone(true);
      setSelected(null);
      onGrabbed?.();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not start download.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <div className="tv-dialog-backdrop" role="dialog" aria-modal="true" aria-label="Choose release">
        <div ref={panel} data-focus-trap="true" className="tv-dialog tv-release-list">
          <h2 className="tv-dialog__title">{label}</h2>
          <div className="tv-chip-row">
            <TvButton label={done ? "Done" : "Back"} onClick={onClose} defaultFocus />
            {!done && (error || result) && <TvButton label="Search again" onClick={() => setAttempt(attempt + 1)} />}
          </div>
          {done ? <p>Download queued. Follow its progress in Downloads.</p> : !result ? (
            <p>{error || "Searching for releases…"}</p>
          ) : (
            <>
              {result.failures.length > 0 && <p>Some sources failed: {result.failures.map(f => f.indexer).join(", ")}</p>}
              {!result.releases.length && <p>No releases found.</p>}
              {result.releases.map(release => {
                const { decision, overridable } = release;
                const details = decision.details;
                return (
                  <div key={release.id} className="tv-release">
                    <div>
                      <strong>{release.title}</strong>
                      <div>{[release.protocol, release.source, details?.quality, details?.hdr, details?.audio,
                        formatBytes(release.size), release.seeders != null && `${release.seeders} seeders`,
                        release.pack && "Pack"].filter(Boolean).join(" · ")}</div>
                      {!decision.allowed && <div>{decision.reasons?.join(", ")}</div>}
                    </div>
                    <TvButton label={decision.allowed ? "Select" : overridable ? "Review override" : "Unavailable"}
                      disabled={!decision.allowed && !overridable} onClick={() => setSelected(release)} />
                  </div>
                );
              })}
            </>
          )}
        </div>
      </div>
      {selected && <TvConfirmDialog open
        title={selected.decision.allowed ? "Start download?" : "Override the release decision?"}
        message={[`Download ${selected.title} (${formatBytes(selected.size)}) for ${label}?`,
          !selected.decision.allowed && selected.decision.reasons?.join(", "), error].filter(Boolean).join(" ")}
        confirmLabel={busy ? "Starting…" : selected.decision.allowed ? "Download" : "Override and download"}
        destructive={!selected.decision.allowed} onConfirm={() => void grab()}
        onCancel={() => { if (!busy) { setSelected(null); setError(""); } }} />}
    </>
  );
}
