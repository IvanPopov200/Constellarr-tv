export type TargetPlatform = "browser" | "webos" | "tizen";

export type TvKey =
  | "Up"
  | "Down"
  | "Left"
  | "Right"
  | "Select"
  | "Back"
  | "Play"
  | "Pause"
  | "PlayPause"
  | "Stop"
  | "FastForward"
  | "Rewind"
  | "Red"
  | "Green"
  | "Yellow"
  | "Blue"
  | "Unknown";

export interface PlatformAdapter {
  readonly platform: TargetPlatform;
  defaultDeviceName(): string;
  /** Initializes TV key registrations and lifecycle hooks; returns a cleanup callback. */
  init(): () => void;
  mapKeyEvent(event: Pick<KeyboardEvent, "key" | "code" | "keyCode">): TvKey;
  exitApp(): void;
  setScreenSaverEnabled(enabled: boolean): void;
  onCursorVisibilityChange(listener: (visible: boolean) => void): () => void;
  onLifecycleChange(listener: (foreground: boolean) => void): () => void;
}
