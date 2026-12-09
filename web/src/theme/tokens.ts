// Mirrors app/src/main/java/app/constellarr/tv/core/theme/Tokens.kt and Constellarr/docs/DESIGN.md.

export const ConstellarrColors = {
  background: "#0A0A0B",
  card: "#141416",
  raised: "#1C1C1E",
  inset: "#0E0E10",
  secondary: "#232325",
  accent: "#2C2C2E",

  foreground: "#F5F5F7",
  mutedForeground: "#A1A1A6",
  faintForeground: "#8E8E93",

  primary: "#F5F5F7",
  primaryForeground: "#0A0A0B",

  signal: "#FF9F0A",
  destructive: "#FF453A",
  success: "#30D158",
  info: "#64D2FF",

  border: "rgba(255, 255, 255, 0.08)",
  borderStrong: "rgba(255, 255, 255, 0.14)",
  input: "rgba(255, 255, 255, 0.12)",

  hueMovies: "#FFD60A",
  hueTv: "#64D2FF",
  hueMusic: "#30D158",
  hueSubtitles: "#BF5AF2",

  glassBackground: "rgba(10, 10, 11, 0.74)",
  glassBorder: "rgba(255, 255, 255, 0.16)",
} as const;

export const ConstellarrSpace = {
  xs: 8,
  sm: 16,
  md: 24,
  lg: 32,
  xl: 48,
  xxl: 64,
  overscanHorizontal: 96,
  overscanVertical: 56,
} as const;

export const ConstellarrRadius = {
  sm: 10,
  md: 16,
  lg: 20,
  xl: 28,
  xxl: 36,
  full: 9999,
} as const;
