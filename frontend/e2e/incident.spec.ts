import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

/**
 * The main journey of the specification: a service fails, the worker opens an incident, a developer
 * investigates it in the UI, takes it, comments and resolves it — and a viewer can only read it.
 */
test("an anomaly opens an incident that is investigated, commented and resolved", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-${runId()}`;
  const { id: serviceId, key } = await admin.createServiceWithKey(name);

  // A deployment, then 50 % of 5xx: the "Erreurs élevées" rule (> 5 % with at least 20 requests).
  await ingest(request, key, [
    event("deployment", { version: "9.9.9", description: "E2E release" }, 120),
    event("heartbeat"),
    ...Array.from({ length: 30 }, (_, i) =>
      event("request", { route: "/api/checkout", status: i % 2 === 0 ? 500 : 200, durationMs: 40 }, 10),
    ),
    event("log", { level: "ERROR", message: `Payment provider timeout ${name}`, requestId: `req-${name}` }, 9),
  ]);
  const incident = await admin.waitForOpenIncident(serviceId);
  expect(incident.title).toBe(`Taux d'erreurs 5xx élevé sur ${name}`);

  // The incident is listed and its page gathers the evidence.
  await page.goto("/incidents");
  await page.getByRole("button", { name: new RegExp(incident.title) }).click();
  await expect(page).toHaveURL(new RegExp(`/incidents/${incident.id}$`));
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(incident.title);
  await expect(page.locator(".notice", { hasText: "Indice temporel" })).toContainText("9.9.9");
  // The evidence is in the investigation timeline tab, which stays open while acting.
  await page.getByRole("tab", { name: /Timeline/ }).click();
  await expect(page).toHaveURL(/tab=timeline/);
  await expect(page.getByText(`Payment provider timeout ${name}`)).toBeVisible();

  // Take it, comment, resolve.
  await page.getByRole("button", { name: "Prendre en charge" }).click();
  await expect(page.getByText("Attribué à Administrator")).toBeVisible();
  await page.getByLabel("Commentaire").fill("Hypothèse : régression de la 9.9.9, rollback en cours.");
  await page.getByRole("button", { name: "Ajouter le commentaire" }).click();
  await expect(page.getByText("Hypothèse : régression de la 9.9.9, rollback en cours.")).toBeVisible();
  await page.getByLabel("Note de résolution (facultative)").fill("Rollback effectué.");
  await page.getByRole("button", { name: "✓ Marquer comme résolu" }).click();

  await expect(page.locator(".badge.status-RESOLVED").first()).toHaveText("Résolu");
  await expect(page.getByText("Statut : En cours → Résolu")).toBeVisible();
  await expect(page.getByRole("button", { name: "Prendre en charge" })).toHaveCount(0);

  // The post-mortem is drafted from all of this.
  await page.getByRole("link", { name: "Post-mortem" }).click();
  await expect(page.getByRole("heading", { level: 1 })).toContainText(`Post-mortem — incident #${incident.id}`);
  await expect(page.getByText("par Administrator : « Rollback effectué. »")).toBeVisible();
  await expect(page.getByText("La version 9.9.9 a été déployée")).toBeVisible();
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "Télécharger (Markdown)" }).click();
  expect((await download).suggestedFilename()).toBe(`postmortem-incident-${incident.id}.md`);
  await admin.disableService(serviceId);
});

test("a viewer reads incidents but cannot act on them or reach administration", async ({ browser, request }) => {
  const admin = await adminApi(request);
  const password = "viewer-password-e2e";
  const email = await admin.createUser("VIEWER", password);

  const context = await browser.newContext({ storageState: { cookies: [], origins: [] } });
  const page = await context.newPage();
  await page.goto("/");
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Mot de passe").fill(password);
  await page.getByRole("button", { name: "Se connecter" }).click();
  await expect(page.getByText("Lecteur", { exact: true })).toBeVisible();

  await expect(page.getByRole("link", { name: "Services", exact: true })).toHaveCount(0);
  await page.goto("/services");
  await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible(); // redirected

  await page.goto("/incidents?open=");
  const first = page.locator(".incident-card").first();
  if ((await first.count()) > 0) {
    await first.click();
    await expect(page.getByText("Lecture seule")).toBeVisible();
    await expect(page.getByRole("button", { name: "Prendre en charge" })).toHaveCount(0);
  }
  await context.close();
});
