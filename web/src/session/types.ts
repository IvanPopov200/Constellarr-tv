// Ported from app/src/main/java/app/constellarr/tv/core/session/SavedConnection.kt.

export interface SavedConnection {
  serverUrl: string;
  token: string;
  /** True for tokens created via device sign-in or pairing, so sign-out revokes them on the server. */
  minted: boolean;
}

export class SavedAddressRefusedError extends Error {
  readonly serverUrl: string;

  constructor(serverUrl: string) {
    super(
      `The saved server address, ${serverUrl}, cannot be used as written, so the app did not contact it. Connect again with your server's address.`,
    );
    this.name = "SavedAddressRefusedError";
    this.serverUrl = serverUrl;
  }
}

export type TokenSignOutStatus = "Revoked" | "Unrevoked" | "Kept";

export interface SignOutResult {
  tokenStatus: TokenSignOutStatus;
  forgotten: boolean;
}

export interface SignOutNotice {
  title: string;
  message: string;
}

export function signOutNotice(result: SignOutResult): SignOutNotice | null {
  const notes: string[] = [];
  if (!result.forgotten) {
    notes.push(
      "This device could not delete its saved connection, so it may be signed in again the next time the app opens.",
    );
  }
  if (result.tokenStatus === "Unrevoked") {
    notes.push(
      "Revocation could not be confirmed: the server did not answer, so this device's token may still work. Revoke it in the web app under Settings -> Connect a phone.",
    );
  }
  if (!result.forgotten && result.tokenStatus === "Kept") {
    notes.push(
      "The pasted token was not revoked; revoke it in the web app if nothing else needs it.",
    );
  }
  if (notes.length === 0) return null;
  return {
    title: result.forgotten ? "Signed out on this device" : "Sign-out may not last",
    message: notes.join(" "),
  };
}

export function connectionEquals(a: SavedConnection | null, b: SavedConnection | null): boolean {
  if (a === b) return true;
  if (!a || !b) return false;
  return a.serverUrl === b.serverUrl && a.token === b.token && a.minted === b.minted;
}
