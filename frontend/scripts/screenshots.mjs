// Captures the README screenshots from a running stack.
//   E2E_ADMIN_PASSWORD=... node scripts/screenshots.mjs [incidentId]
import { chromium } from "@playwright/test";
import { mkdirSync } from "node:fs";

const base = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const out = "../docs/screenshots";
const incidentId = process.argv[2];
mkdirSync(out, { recursive: true });

const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, locale: "fr-FR" });

await page.goto(base);
await page.getByLabel("Email").fill(process.env.E2E_ADMIN_EMAIL ?? "admin@incidentradar.local");
await page.getByLabel("Mot de passe").fill(process.env.E2E_ADMIN_PASSWORD ?? "");
await page.getByRole("button", { name: "Se connecter" }).click();
await page.getByRole("heading", { name: "Dashboard" }).waitFor();

async function shot(name, path, ready, height = 900) {
  await page.setViewportSize({ width: 1440, height });
  await page.goto(base + path);
  await ready();
  await page.waitForLoadState("networkidle");
  await page.waitForTimeout(800); // charts animate their first render
  await page.screenshot({ path: `${out}/${name}.png` });
  console.log(`${name}.png`);
}

await shot("dashboard", "/", async () => {
  // Production only: hides the services left behind by the end-to-end tests.
  await page.getByLabel("Environnement").selectOption("PRODUCTION");
  await page.locator(".recharts-surface").first().waitFor();
});
await shot("incidents", "/incidents", () => page.locator(".incident-card").first().waitFor());
await shot("map", "/map", () => page.locator(".map-node").first().waitFor());
await shot("slo", "/slo", () => page.locator(".slo-card").first().waitFor(), 1000);
if (incidentId) {
  await shot("incident", `/incidents/${incidentId}`, () => page.locator(".recharts-surface").first().waitFor(), 1300);
  await shot(
    "replay",
    `/incidents/${incidentId}`,
    async () => {
      await page.getByTestId("replay-time").waitFor();
      // The replay opens one minute before the failure: show the minute after it started.
      await page.getByLabel("Minute du replay").press("ArrowRight");
      await page.getByLabel("Minute du replay").press("ArrowRight");
      await page.getByRole("heading", { name: "Replay de la panne" }).scrollIntoViewIfNeeded();
    },
    900,
  );
  await shot("postmortem", `/incidents/${incidentId}/postmortem`, () => page.getByText("Pistes sur la cause").waitFor(), 1250);
}
await shot("logs", "/logs?level=ERROR&period=6h", () => page.locator("tbody tr").first().waitFor());
await shot("rules", "/rules", () => page.getByText("Comportement inhabituel").waitFor());
await shot("api-docs", "/api/docs", () => page.getByText("/api/ingest/batch").first().waitFor());

await browser.close();
