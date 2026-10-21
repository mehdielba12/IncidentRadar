import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [react()],
  build: {
    rollupOptions: {
      output: {
        // Libraries change less often than the application: separate files stay cached across releases.
        manualChunks(id: string) {
          if (!id.includes("node_modules")) return undefined;
          if (/node_modules[\\/](react|react-dom|scheduler|react-router)[\\/]/.test(id)) return "react";
          if (id.includes("@tanstack")) return "query";
          return undefined;
        },
      },
    },
  },
  server: {
    port: 5173,
    // In development the API runs on 8080; proxying avoids CORS and mirrors the nginx setup.
    proxy: { "/api": "http://localhost:8080" },
  },
  test: {
    environment: "node",
    // Playwright end-to-end tests live in e2e/ and run with `npm run e2e`.
    include: ["src/**/*.test.ts", "src/**/*.test.tsx"],
  },
});
