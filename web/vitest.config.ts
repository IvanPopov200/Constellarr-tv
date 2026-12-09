import path from "node:path";
import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  resolve: {
    alias: {
      "@flavor-routes": path.resolve(__dirname, "src/navigation/FullFlavorRoutes.tsx"),
    },
  },
  plugins: [react()],
  define: {
    __CONSTELLARR_PLATFORM__: JSON.stringify("browser"),
    __CONSTELLARR_STORE_EDITION__: JSON.stringify(false),
    __CONSTELLARR_APP_VERSION__: JSON.stringify("0.1.0-test"),
  },
  test: {
    environment: "jsdom",
    globals: true,
    include: ["src/**/*.test.ts", "src/**/*.test.tsx"],
  },
});
