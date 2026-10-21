import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

test("the team works an incident in its war room", async ({ page, request }) => {
  test.setTimeout(120_000);
  const admin = await adminApi(request);
  const id = runId();
  const service = await admin.createServiceWithKey(`e2e-war-${id}`);
  await ingest(request, service.key, [
    event("heartbeat"),
    ...Array.from({ length: 40 }, (_, i) => event("request", { route: "/pay", status: i % 2 ? 200 : 503, durationMs: 40 }, 10)),
  ]);
  const incident = await admin.waitForOpenIncident(service.id);

  await page.goto(`/incidents/${incident.id}?tab=warroom`);
  const chat = page.getByRole("region", { name: "Discussion en direct" });
  await chat.getByRole("textbox").fill(`Je regarde les logs ${id}`);
  await chat.getByRole("textbox").press("Enter");
  await expect(chat.locator(".war-msg-text")).toContainText(`Je regarde les logs ${id}`);

  await page.getByRole("button", { name: "Je prends" }).first().click();
  await expect(page.getByRole("combobox", { name: "Commandant d'incident" })).not.toHaveValue("");

  await page.getByRole("button", { name: "Identifié" }).click();
  await page.getByRole("textbox", { name: "Message public" }).fill(`Cause trouvée ${id}`);
  await page.getByRole("button", { name: "Publier" }).click();
  await expect(page.getByText("Mise à jour publiée.")).toBeVisible();
  await expect(page.locator(".war-updates")).toContainText(`Cause trouvée ${id}`);

  await page.getByRole("tab", { name: /Timeline/ }).click();
  await expect(page.getByText("Mise à jour publique : Identifié")).toBeVisible();
  await admin.disableService(service.id);
});

test("the weekly report of last week is shown", async ({ page }) => {
  await page.goto("/reports");
  await expect(page.getByRole("heading", { name: "Rapports" })).toBeVisible();
  await expect(page.locator(".report-summary-text")).toContainText("Semaine du");
  await expect(page.locator(".kpi").first()).toContainText("Incidents");
  await expect(page.getByRole("navigation", { name: "Semaines" }).locator(".report-week")).not.toHaveCount(0);
});
