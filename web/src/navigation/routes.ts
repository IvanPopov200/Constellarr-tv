// Hash-based TV route types and serialization.
// Routes carry Constellarr IDs only — never Jellyfin tokens or stream URLs.

export type TopTab = "search" | "home" | "library" | "explore" | "downloads" | "account";

export type TvRoute =
  | { kind: "home" }
  | { kind: "library" }
  | { kind: "search" }
  | { kind: "explore" }
  | { kind: "downloads" }
  | { kind: "account" }
  | { kind: "movie"; movieId: string }
  | { kind: "series"; seriesId: string }
  | { kind: "exploreTitle"; mediaType: string; tmdbId: number }
  | { kind: "requests" }
  | { kind: "playerMovie"; movieId: string }
  | { kind: "playerEpisode"; seriesId: string; episodeId: string };

export function routeToHash(route: TvRoute): string {
  switch (route.kind) {
    case "home":
      return "#/home";
    case "library":
      return "#/library";
    case "search":
      return "#/search";
    case "explore":
      return "#/explore";
    case "downloads":
      return "#/downloads";
    case "account":
      return "#/account";
    case "movie":
      return `#/movie/${encodeURIComponent(route.movieId)}`;
    case "series":
      return `#/series/${encodeURIComponent(route.seriesId)}`;
    case "exploreTitle":
      return `#/explore/${encodeURIComponent(route.mediaType)}/${route.tmdbId}`;
    case "requests":
      return "#/requests";
    case "playerMovie":
      return `#/player/movie/${encodeURIComponent(route.movieId)}`;
    case "playerEpisode":
      return `#/player/episode/${encodeURIComponent(route.seriesId)}/${encodeURIComponent(route.episodeId)}`;
  }
}

export function isTopLevelRoute(route: TvRoute): boolean {
  return (
    route.kind === "home" ||
    route.kind === "library" ||
    route.kind === "search" ||
    route.kind === "explore" ||
    route.kind === "downloads" ||
    route.kind === "account"
  );
}

export function parseHashToRoute(hash: string, allowFullFlavor: boolean): TvRoute {
  const cleaned = hash.replace(/^#\/?/, "").trim();
  if (!cleaned) return { kind: "home" };
  const parts = cleaned.split("/").map((seg) => {
    try {
      return decodeURIComponent(seg);
    } catch {
      return seg;
    }
  });
  const head = parts[0] ?? "";
  if (head === "home") return { kind: "home" };
  if (head === "library") return { kind: "library" };
  if (head === "search") return { kind: "search" };
  if (head === "account") return { kind: "account" };
  if (head === "movie" && parts[1]) return { kind: "movie", movieId: parts[1] };
  if (head === "series" && parts[1]) return { kind: "series", seriesId: parts[1] };
  if (head === "player" && parts[1] === "movie" && parts[2]) {
    return { kind: "playerMovie", movieId: parts[2] };
  }
  if (head === "player" && parts[1] === "episode" && parts[2] && parts[3]) {
    return { kind: "playerEpisode", seriesId: parts[2], episodeId: parts[3] };
  }
  if (allowFullFlavor) {
    if (head === "explore" && parts[1] && parts[2]) {
      const tmdbId = Number(parts[2]);
      if (Number.isInteger(tmdbId) && tmdbId > 0) {
        return { kind: "exploreTitle", mediaType: parts[1], tmdbId };
      }
    }
    if (head === "explore") return { kind: "explore" };
    if (head === "requests") return { kind: "requests" };
    if (head === "downloads") return { kind: "downloads" };
  }
  return { kind: "home" };
}
