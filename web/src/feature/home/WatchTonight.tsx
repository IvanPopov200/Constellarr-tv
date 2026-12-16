import { useEffect, useState } from "react";
import { DiscoveryApi, type LibraryPick } from "../../api";
import type { SessionState } from "../../session";
import { TvButton, TvPosterCard } from "../../ui/TvPrimitives";

export function WatchTonight({ signedIn, onOpenMovie, onOpenSeries }: {
  signedIn: Extract<SessionState, {status: "signedIn"}>;
  onOpenMovie: (id: string) => void;
  onOpenSeries: (id: string) => void;
}) {
  const { api, connection } = signedIn;
  const [available, setAvailable] = useState(false);
  const [loading, setLoading] = useState(false);
  const [mood, setMood] = useState("");
  const [message, setMessage] = useState("");
  const [picks, setPicks] = useState<LibraryPick[]>([]);
  useEffect(() => {
    const controller = new AbortController();
    void DiscoveryApi.watchAvailable(api, controller.signal).then(status => setAvailable(status.configured), () => {});
    return () => controller.abort();
  }, [api]);

  async function pick(label: string) {
    if (loading) return;
    setLoading(true);
    setPicks([]);
    setMood(label);
    setMessage("Picking from your library…");
    try {
      const results = await DiscoveryApi.watchTonight(api, label, label.startsWith("Quick") ? 100 : undefined);
      setPicks(results);
      setMessage(results[0]?.reason ?? "No matches. Try another mood.");
    } catch {
      setMessage("Could not load suggestions. Choose a mood to try again.");
    } finally {
      setLoading(false);
    }
  }

  if (!available) return null;
  return (
    <section className="tv-rail">
      <h2 className="tv-rail__title">Watch tonight</h2>
      <div className="tv-chip-row">
        {["Surprise me", "Quick (under 100m)", "Gripping", "Comfort", "Mind-bending", "Comedy"].map(label =>
          <TvButton key={label} label={label} onClick={() => void pick(label)}
            variant={mood === label ? "primary" : "secondary"} />
        )}
      </div>
      {message && <p role="status" className="tv-page-subtitle">{message}</p>}
      {!!picks.length && <div className="tv-rail__track">
        {picks.map(item => (
          <TvPosterCard key={item.libraryId} title={item.title} subtitle={item.year?.toString()}
            posterUrl={item.poster} serverUrl={connection.serverUrl} token={connection.token}
            onFocus={() => setMessage(item.reason)}
            onClick={() => (item.mediaType === "movie" ? onOpenMovie : onOpenSeries)(item.libraryId)} />
        ))}
      </div>}
    </section>
  );
}
