import { defineConfig, devices } from "@playwright/test";

/**
 * End-to-end tests against a running stack (docker compose up): real browser, real API, real worker.
 *
 *   E2E_ADMIN_EMAIL=... E2E_ADMIN_PASSWORD=... npm run e2e
 */
export default defineConfig({
  testDir: "e2e",
  // One worker: the tests share the platform (and its login rate limits), like real users would.
  workers: 1,
  timeout: 90_000,
  expect: { timeout: 10_000 },
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000",
    locale: "fr-FR",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
  },
  projects: [
    { name: "setup", testMatch: /auth\.setup\.ts/ },
    {
      name: "chromium",
      use: { ...devices["Desktop Chrome"], storageState: "e2e/.auth/admin.json" },
      dependencies: ["setup"],
    },
    {
      name: "tablet",
      use: { ...devices["iPad (gen 7)"], browserName: "chromium", storageState: "e2e/.auth/admin.json" },
      dependencies: ["setup"],
      testMatch: /layout\.spec\.ts/,
    },
  ],
});
