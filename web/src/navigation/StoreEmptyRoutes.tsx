// Store-edition stub aliased by vite.config.ts when VITE_STORE_EDITION=true.
// Guarantees Explore, Requests, and Downloads modules are never bundled into official LG/Samsung store builds.

import type { ReactNode } from "react";
import type { SessionState } from "../session";
import type { FullFlavorRouteHandlers } from "./FullFlavorRoutes";
import type { TvRoute } from "./routes";

export function renderFullFlavorRoute(
  _route: TvRoute,
  _handlers: FullFlavorRouteHandlers,
): ReactNode {
  return null;
}

export async function fetchActiveDownloadCount(
  _signedIn: Extract<SessionState, { status: "signedIn" }>,
  _signal?: AbortSignal,
): Promise<number> {
  return 0;
}
