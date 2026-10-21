import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

test("the dashboard shows a service's metrics and the log search finds its logs", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-${runId()}`;
  const { id, key } = await admin.createServiceWithKey(name);
  await ingest(request, key, [
    event("heartbeat"),
    ...Array.from({ length: 10 }, () => event("request", { route: "/api/items", status: 200, durationMs: 120 })),
    event("log", { level: "WARN", message: `Slow query on items ${name}`, requestId: `req-${name}` }),
  ]);

  await page.goto("/");
  const card = page.locator(".service-card", { hasText: name });
  await expect(card).toContainText("10");
  await expect(card).toContainText("0 %");
  await expect(card).toContainText("120 ms");

  await page.goto("/logs");
  await page.getByLabel("Rechercher dans le message").fill(name);
  await page.getByRole("button", { name: "Rechercher" }).click();
  await expect(page.getByText("1 résultat")).toBeVisible();
  await page.getByText(`Slow query on items ${name}`).click();
  await expect(page.getByRole("complementary", { name: "Détail du log" })).toContainText(`req-${name}`);
  await admin.disableService(id);
});

test("the API documentation is published", async ({ page }) => {
  await page.goto("/api/docs");
  await expect(page.getByText("IncidentRadar API").first()).toBeVisible();
  await expect(page.getByText("/api/ingest/batch").first()).toBeVisible();
});

test("an administrator sets an availability objective and its error budget is shown", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-slo-${runId()}`;
  const { id } = await admin.createServiceWithKey(name);

  await page.goto("/slo");
  await page.getByRole("button", { name: `${name} : définir un objectif` }).click();
  await page.getByRole("combobox", { name: "Objectif" }).selectOption("0.999");
  await expect(page.getByText("autorise 0,1 % de requêtes en échec")).toBeVisible();
  await page.getByRole("button", { name: "Enregistrer" }).click();

  const card = page.getByTestId(`slo-${name}`);
  await expect(card).toContainText("objectif 99,9 % · 28 j");
  await expect(card).toContainText("aucune requête sur la fenêtre");
  await admin.disableService(id);
});
