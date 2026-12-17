import { useEffect, useRef, useState, type JSX, type KeyboardEvent } from "react";
import {
  ApiClient,
  ApiError,
  AuthApi,
  type AuthStatus,
  deviceDisplayName,
  isAbortError,
  isJellyfinCleartext,
  JELLYFIN_CLEARTEXT_MESSAGE,
  normalizePairingCode,
  normalizeServerUrl,
  parsePastedToken,
  sendsInTheClear,
} from "../../api";
import type { PlatformAdapter } from "../../platform/types";
import type { SavedConnection, SessionManager } from "../../session";
import { ConstellarrBrandMark } from "../../ui/BrandMark";
import { useBackHandler, usePointerFocusHandlers, useTvFocus } from "../../ui/focus";
import { TvButton, TvConfirmDialog } from "../../ui/TvPrimitives";

type ConnectMethod = "code" | "local" | "jellyfin" | "token";

interface ConnectMethodMeta {
  id: ConnectMethod;
  label: string;
  submitLabel: string;
  secretName: string;
}

const METHOD_META: Record<ConnectMethod, ConnectMethodMeta> = {
  code: {
    id: "code",
    label: "Pairing code",
    submitLabel: "Pair this TV",
    secretName: "pairing code",
  },
  local: {
    id: "local",
    label: "Account",
    submitLabel: "Sign in",
    secretName: "password",
  },
  jellyfin: {
    id: "jellyfin",
    label: "Account",
    submitLabel: "Sign in",
    secretName: "password",
  },
  token: {
    id: "token",
    label: "API token",
    submitLabel: "Connect",
    secretName: "token",
  },
};

interface CheckedServer {
  serverUrl: string;
  status: AuthStatus;
}

interface PendingCleartextSubmit {
  serverUrl: string;
  method: ConnectMethod;
  pastedConnection: SavedConnection | null;
}

const LAST_SERVER_KEY = "constellarr.tv.lastServerUrl.v1";

function readLastServerUrl(): string {
  if (typeof window === "undefined") return "";
  try {
    return window.localStorage.getItem(LAST_SERVER_KEY) ?? "";
  } catch {
    return "";
  }
}

function writeLastServerUrl(url: string): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(LAST_SERVER_KEY, url);
  } catch {
    // Ignore storage errors on restricted TV environments.
  }
}

function availableConnectMethods(jellyfinEnabled: boolean): ConnectMethod[] {
  const list: ConnectMethod[] = ["code", jellyfinEnabled ? "jellyfin" : "local"];
  list.push("token");
  return list;
}

function resolveConnectMethod(current: ConnectMethod, jellyfinEnabled: boolean): ConnectMethod {
  const available = availableConnectMethods(jellyfinEnabled);
  return available.includes(current) ? current : "code";
}

function isConnectFormReady(
  method: ConnectMethod,
  username: string,
  password: string,
  code: string,
  token: string,
): boolean {
  switch (method) {
    case "code":
      return normalizePairingCode(code).length > 0;
    case "jellyfin":
      return username.trim().length > 0;
    case "local":
      return username.trim().length > 0 && password.length > 0;
    case "token":
      return token.trim().length > 0;
  }
}

function cleartextWarningMessage(serverUrl: string, method: ConnectMethod): string {
  const secretName = METHOD_META[method].secretName;
  return (
    `${serverUrl} uses http:// and is not on your home network or tailnet, so your ${secretName} ` +
    "and everything after it would cross the internet unencrypted, where others could read or change it. " +
    "Use an https:// address if the server has one."
  );
}

function toSentence(text: string): string {
  const trimmed = text.trim();
  if (trimmed.length === 0) return "Try again.";
  const capitalized = trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
  return /[.!?]$/.test(capitalized) ? capitalized : `${capitalized}.`;
}

function describeAddressProblem(error: unknown): string {
  if (!(error instanceof ApiError)) return "Something went wrong. Try again.";
  switch (error.kind) {
    case "Network":
      return "Constellarr could not be reached at this address. Check the address and network. Packaged TV apps also need a server address that permits cross-origin TV requests.";
    case "Redirected":
      return error.message;
    case "NotFound":
      return "This address answers, but not as Constellarr. Check the port and any base path, such as /constellarr.";
    case "RateLimited":
      return "The server is refusing requests for now. Wait a few minutes, then try again.";
    default:
      return `The server could not answer: ${toSentence(error.message)} Try again in a moment.`;
  }
}

function describeSignInProblem(error: unknown, method: ConnectMethod): string {
  if (!(error instanceof ApiError)) return "Something went wrong. Try again.";
  if (method === "jellyfin" && isJellyfinCleartext(error)) {
    return JELLYFIN_CLEARTEXT_MESSAGE;
  }
  switch (error.kind) {
    case "Network":
    case "NotFound":
    case "Redirected":
      return describeAddressProblem(error);
    case "RateLimited":
      return "Too many attempts. Wait a few minutes, then try again.";
    case "Unauthorized":
      if (method === "token") {
        return "The server did not accept that token. Create a new one in the web app, or sign in instead.";
      }
      return toSentence(error.message);
    case "Invalid":
      if (method === "local") {
        return "The name or password is incorrect. Check both and try again.";
      }
      if (method === "code") {
        return "That code has expired, was already used, or was mistyped. Show a new code in the web app under Settings → Connect a phone.";
      }
      return toSentence(error.message);
    default:
      return toSentence(error.message);
  }
}

function ConnectCallout({
  title,
  message,
  tone,
}: {
  title: string;
  message: string;
  tone: "signal" | "destructive";
}) {
  const borderColor =
    tone === "destructive" ? "rgba(255, 69, 58, 0.45)" : "rgba(255, 159, 10, 0.45)";
  const titleColor = tone === "destructive" ? "var(--color-destructive)" : "var(--color-signal)";
  return (
    <div
      role="alert"
      style={{
        background: "var(--color-inset)",
        border: `1px solid ${borderColor}`,
        borderRadius: "var(--radius-md)",
        padding: "20px 24px",
        marginBottom: 24,
      }}
    >
      <div style={{ fontSize: 23, fontWeight: 700, color: titleColor }}>{title}</div>
      <div
        style={{
          marginTop: 6,
          fontSize: 22,
          lineHeight: 1.4,
          color: "var(--color-muted-foreground)",
        }}
      >
        {message}
      </div>
    </div>
  );
}

export function ConnectScreen(props: {
  session: SessionManager;
  platform: PlatformAdapter;
  savedProblem: string | null;
}): JSX.Element {
  const { session, platform, savedProblem } = props;
  const pointer = usePointerFocusHandlers();
  const { focusFirstInScope, moveFocus } = useTvFocus();

  const [address, setAddress] = useState<string>(() => readLastServerUrl());
  const [checkedServer, setCheckedServer] = useState<CheckedServer | null>(null);
  const [selectedMethod, setSelectedMethod] = useState<ConnectMethod>("code");
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [tokenInput, setTokenInput] = useState("");
  const [addressError, setAddressError] = useState<string | null>(null);
  const [signInError, setSignInError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [pendingCleartext, setPendingCleartext] = useState<PendingCleartextSubmit | null>(null);

  const activeAbortRef = useRef<AbortController | null>(null);
  const cardRef = useRef<HTMLDivElement | null>(null);

  const cancelActiveRequest = () => {
    if (activeAbortRef.current) {
      activeAbortRef.current.abort();
      activeAbortRef.current = null;
    }
    setBusy(false);
  };

  const clearTypedSecrets = (clearUsername = false) => {
    if (clearUsername) setUsername("");
    setPassword("");
    setCode("");
    setTokenInput("");
    setSignInError(null);
    setPendingCleartext(null);
  };

  useEffect(() => {
    return () => {
      if (activeAbortRef.current) {
        activeAbortRef.current.abort();
        activeAbortRef.current = null;
      }
    };
  }, []);

  const stepKey = checkedServer
    ? checkedServer.status.setupRequired
      ? "setup"
      : "signin"
    : "address";

  useEffect(() => {
    const frame = window.requestAnimationFrame(() => {
      focusFirstInScope(cardRef.current);
    });
    return () => window.cancelAnimationFrame(frame);
  }, [stepKey, focusFirstInScope]);

  useBackHandler(() => {
    if (!checkedServer) return false;
    cancelActiveRequest();
    setCheckedServer(null);
    clearTypedSecrets(true);
    return true;
  }, checkedServer !== null && pendingCleartext === null);

  const checkServer = async (rawAddress: string) => {
    const normalized = normalizeServerUrl(rawAddress);
    if (!normalized.ok) {
      setAddressError(normalized.error);
      return;
    }
    cancelActiveRequest();
    setAddressError(null);
    setSignInError(null);
    setBusy(true);

    const controller = new AbortController();
    activeAbortRef.current = controller;

    try {
      const status = await AuthApi.status(
        new ApiClient({ serverUrl: normalized.value }),
        controller.signal,
      );
      if (activeAbortRef.current !== controller) return;
      writeLastServerUrl(normalized.value);
      setAddress(normalized.value);
      setCheckedServer({ serverUrl: normalized.value, status });
      setSelectedMethod((prev) => resolveConnectMethod(prev, status.jellyfin));
      clearTypedSecrets(false);
    } catch (err) {
      if (isAbortError(err) || activeAbortRef.current !== controller) return;
      setCheckedServer(null);
      setAddressError(describeAddressProblem(err));
    } finally {
      if (activeAbortRef.current === controller) {
        activeAbortRef.current = null;
        setBusy(false);
      }
    }
  };

  const executeSubmit = async (
    serverUrl: string,
    method: ConnectMethod,
    pastedConnection: SavedConnection | null,
  ) => {
    cancelActiveRequest();
    setSignInError(null);
    setBusy(true);

    const submittedName = username.trim();
    const submittedPassword = password;
    const submittedCode = normalizePairingCode(code);
    const submittedToken = tokenInput;
    const device = deviceDisplayName(platform.defaultDeviceName());

    const controller = new AbortController();
    activeAbortRef.current = controller;

    try {
      let connection: SavedConnection;
      if (method === "code") {
        const access = await AuthApi.pair(
          new ApiClient({ serverUrl }),
          submittedCode,
          device,
          controller.signal,
        );
        connection = { serverUrl, token: access.token, minted: true };
      } else if (method === "local" || method === "jellyfin") {
        const access = await AuthApi.signIn(
          new ApiClient({ serverUrl }),
          submittedName,
          submittedPassword,
          method,
          device,
          controller.signal,
        );
        connection = { serverUrl, token: access.token, minted: true };
      } else {
        if (pastedConnection) {
          connection = pastedConnection;
        } else {
          const parsed = parsePastedToken(submittedToken, serverUrl);
          if (!parsed.ok) {
            setSignInError(parsed.error);
            return;
          }
          connection = parsed.value;
        }
      }
      if (activeAbortRef.current !== controller) return;
      writeLastServerUrl(connection.serverUrl);
      await session.connect(connection);
    } catch (err) {
      if (isAbortError(err) || activeAbortRef.current !== controller) return;
      setSignInError(describeSignInProblem(err, method));
    } finally {
      if (activeAbortRef.current === controller) {
        activeAbortRef.current = null;
        setBusy(false);
      }
    }
  };

  const requestSubmit = (server: CheckedServer, method: ConnectMethod) => {
    if (busy) return;
    if (!isConnectFormReady(method, username, password, code, tokenInput)) return;

    let pasted: SavedConnection | null = null;
    if (method === "token") {
      const parsed = parsePastedToken(tokenInput, server.serverUrl);
      if (!parsed.ok) {
        setSignInError(parsed.error);
        return;
      }
      pasted = parsed.value;
    }

    const targetUrl = pasted ? pasted.serverUrl : server.serverUrl;
    setSignInError(null);
    if (sendsInTheClear(targetUrl)) {
      setPendingCleartext({ serverUrl: targetUrl, method, pastedConnection: pasted });
    } else {
      void executeSubmit(targetUrl, method, pasted);
    }
  };

  const methods = checkedServer ? availableConnectMethods(checkedServer.status.jellyfin) : [];
  const activeMethod = checkedServer
    ? resolveConnectMethod(selectedMethod, checkedServer.status.jellyfin)
    : "code";
  const activeMeta = METHOD_META[activeMethod];
  const formReady = isConnectFormReady(activeMethod, username, password, code, tokenInput);

  const onAddressKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter" && address.trim().length > 0 && !busy) {
      e.preventDefault();
      void checkServer(address);
    }
  };

  const onSubmitKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter" && checkedServer && !busy) {
      e.preventDefault();
      requestSubmit(checkedServer, activeMethod);
    }
  };

  const onUsernameKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      e.preventDefault();
      moveFocus("Down");
    }
  };

  return (
    <main
      style={{
        width: "100%",
        height: "100%",
        overflowY: "auto",
        background:
          "linear-gradient(180deg, rgba(255,255,255,0.05) 0%, rgba(10,10,11,0) 45%), var(--color-background)",
        padding: "var(--overscan-y) var(--overscan-x)",
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
      }}
    >
      <div
        ref={cardRef}
        className="tv-panel"
        style={{
          width: "100%",
          maxWidth: 960,
          padding: 52,
          marginBottom: 0,
        }}
      >
        <div
          style={{
            display: "flex",
            alignItems: "center",
            marginBottom: 32,
          }}
        >
          <div
            style={{
              width: 64,
              height: 64,
              borderRadius: "var(--radius-md)",
              background: "var(--color-raised)",
              border: "1px solid var(--color-border-strong)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              marginRight: 20,
              flexShrink: 0,
            }}
          >
            <ConstellarrBrandMark size={38} />
          </div>
          <span
            style={{
              fontSize: 34,
              fontWeight: 700,
              letterSpacing: "-0.02em",
            }}
          >
            Constellarr
          </span>
        </div>

        {savedProblem && savedProblem.trim().length > 0 ? (
          <ConnectCallout title="Signed out" message={savedProblem} tone="signal" />
        ) : null}

        {checkedServer === null ? (
          <div>
            <h1 className="tv-page-title" style={{ marginBottom: 10 }}>
              Connect to Constellarr
            </h1>
            <p className="tv-page-subtitle" style={{ marginBottom: 32 }}>
              Enter the address of your Constellarr server, the one you open in a browser.
            </p>

            <div className="tv-field">
              <label htmlFor="connect-server-url" className="tv-field__label">
                Server address
              </label>
              <input
                id="connect-server-url"
                type="url"
                className="tv-input"
                data-focusable="true"
                data-focus-default="true"
                placeholder="http://192.168.1.10:8080"
                autoComplete="url"
                spellCheck={false}
                value={address}
                onChange={(e) => {
                  cancelActiveRequest();
                  setAddress(e.target.value);
                  setAddressError(null);
                }}
                onKeyDown={onAddressKeyDown}
                {...pointer}
              />
            </div>

            {addressError ? (
              <ConnectCallout
                title="Could not reach server"
                message={addressError}
                tone="destructive"
              />
            ) : null}

            <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 28 }}>
              <TvButton
                label={busy ? "Checking…" : "Continue"}
                variant="primary"
                disabled={address.trim().length === 0 || busy}
                onClick={() => {
                  void checkServer(address);
                }}
              />
            </div>
          </div>
        ) : (
          <div>
            <h1 className="tv-page-title" style={{ marginBottom: 24 }}>
              Sign in
            </h1>

            <div
              style={{
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
                background: "var(--color-inset)",
                border: "1px solid var(--color-border)",
                borderRadius: "var(--radius-lg)",
                padding: "20px 28px",
                marginBottom: 28,
              }}
            >
              <div style={{ minWidth: 0, flex: 1, marginRight: 24 }}>
                <div style={{ fontSize: 20, color: "var(--color-muted-foreground)" }}>Server</div>
                <div
                  style={{
                    marginTop: 4,
                    fontSize: 25,
                    fontWeight: 600,
                    overflow: "hidden",
                    textOverflow: "ellipsis",
                    whiteSpace: "nowrap",
                  }}
                >
                  {checkedServer.serverUrl}
                </div>
              </div>
              <TvButton
                label="Change server"
                variant="secondary"
                disabled={busy}
                onClick={() => {
                  cancelActiveRequest();
                  setCheckedServer(null);
                  clearTypedSecrets(true);
                }}
              />
            </div>

            {checkedServer.status.setupRequired ? (
              <div>
                <ConnectCallout
                  title="Finish setup in the web app"
                  message="This server has no accounts yet. Open its address in a browser, create the administrator account, then check again."
                  tone="signal"
                />
                <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 24 }}>
                  <TvButton
                    label={busy ? "Checking…" : "Check again"}
                    variant="primary"
                    defaultFocus
                    disabled={busy}
                    onClick={() => {
                      void checkServer(checkedServer.serverUrl);
                    }}
                  />
                </div>
              </div>
            ) : (
              <div>
                <div className="tv-chip-row" role="tablist" aria-label="Sign-in method">
                  {methods.map((option) => {
                    const meta = METHOD_META[option];
                    const active = option === activeMethod;
                    return (
                      <button
                        key={option}
                        type="button"
                        role="tab"
                        aria-selected={active}
                        data-focusable="true"
                        className={`tv-chip ${active ? "tv-chip--active" : ""}`}
                        onClick={() => {
                          if (option !== activeMethod) {
                            cancelActiveRequest();
                            setSelectedMethod(option);
                            clearTypedSecrets(false);
                          }
                        }}
                        {...pointer}
                      >
                        {meta.label}
                      </button>
                    );
                  })}
                </div>

                {activeMethod === "code" ? (
                  <div>
                    <p
                      style={{
                        margin: "0 0 20px",
                        fontSize: 23,
                        lineHeight: 1.45,
                        color: "var(--color-muted-foreground)",
                      }}
                    >
                      In Constellarr web, open Settings → Connect a phone and enter the code.
                    </p>
                    <div className="tv-field">
                      <label htmlFor="connect-pairing-code" className="tv-field__label">
                        Pairing code
                      </label>
                      <input
                        id="connect-pairing-code"
                        type="text"
                        className="tv-input"
                        data-focusable="true"
                        data-focus-default="true"
                        placeholder="ABCD-1234"
                        autoCapitalize="characters"
                        autoComplete="off"
                        spellCheck={false}
                        value={code}
                        onChange={(e) => {
                          setCode(e.target.value);
                          setSignInError(null);
                        }}
                        onKeyDown={onSubmitKeyDown}
                        {...pointer}
                      />
                    </div>
                  </div>
                ) : null}

                {activeMethod === "local" || activeMethod === "jellyfin" ? (
                  <div>
                    <div className="tv-field">
                      <label htmlFor="connect-username" className="tv-field__label">
                        Account name
                      </label>
                      <input
                        id="connect-username"
                        type="text"
                        className="tv-input"
                        data-focusable="true"
                        data-focus-default="true"
                        autoComplete="username"
                        spellCheck={false}
                        value={username}
                        onChange={(e) => {
                          setUsername(e.target.value);
                          setSignInError(null);
                        }}
                        onKeyDown={onUsernameKeyDown}
                        {...pointer}
                      />
                    </div>
                    <div className="tv-field">
                      <label htmlFor="connect-password" className="tv-field__label">
                        {activeMethod === "jellyfin" ? "Password (if set)" : "Password"}
                      </label>
                      <input
                        id="connect-password"
                        type="password"
                        className="tv-input"
                        data-focusable="true"
                        autoComplete="current-password"
                        value={password}
                        onChange={(e) => {
                          setPassword(e.target.value);
                          setSignInError(null);
                        }}
                        onKeyDown={onSubmitKeyDown}
                        {...pointer}
                      />
                    </div>
                  </div>
                ) : null}

                {activeMethod === "token" ? (
                  <div>
                    <p
                      style={{
                        margin: "0 0 20px",
                        fontSize: 23,
                        lineHeight: 1.45,
                        color: "var(--color-muted-foreground)",
                      }}
                    >
                      Paste an API token or setup JSON copied from Settings in the web app. For playback, use a pairing code or account.
                    </p>
                    <div className="tv-field">
                      <label htmlFor="connect-token" className="tv-field__label">
                        API token or setup JSON
                      </label>
                      <input
                        id="connect-token"
                        type="password"
                        className="tv-input"
                        data-focusable="true"
                        data-focus-default="true"
                        placeholder="ctlr_…"
                        autoComplete="off"
                        spellCheck={false}
                        value={tokenInput}
                        onChange={(e) => {
                          setTokenInput(e.target.value);
                          setSignInError(null);
                        }}
                        onKeyDown={onSubmitKeyDown}
                        {...pointer}
                      />
                    </div>
                  </div>
                ) : null}

                {signInError ? (
                  <ConnectCallout title="Could not sign in" message={signInError} tone="destructive" />
                ) : null}

                <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 28 }}>
                  <TvButton
                    label={busy ? "Connecting…" : activeMeta.submitLabel}
                    variant="primary"
                    disabled={!formReady || busy}
                    onClick={() => requestSubmit(checkedServer, activeMethod)}
                  />
                </div>
              </div>
            )}
          </div>
        )}
      </div>

      <TvConfirmDialog
        open={pendingCleartext !== null}
        title="Not encrypted"
        message={
          pendingCleartext
            ? cleartextWarningMessage(pendingCleartext.serverUrl, pendingCleartext.method)
            : ""
        }
        confirmLabel="Send anyway"
        cancelLabel="Cancel"
        destructive
        onConfirm={() => {
          if (!pendingCleartext) return;
          const next = pendingCleartext;
          setPendingCleartext(null);
          void executeSubmit(next.serverUrl, next.method, next.pastedConnection);
        }}
        onCancel={() => setPendingCleartext(null)}
      />
    </main>
  );
}
