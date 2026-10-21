import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

test("a request is drawn as a waterfall across the services it went through", async ({ page, request }) => {
  const admin = await adminApi(request);
  const id = runId();
  const gateway = await admin.createServiceWithKey(`e2e-tgw-${id}`);
  const stock = await admin.createServiceWithKey(`e2e-tstock-${id}`);
  const requestId = `trace-${id}`;
  const end = Date.now() - 5_000;
  // The gateway request lasts 400 ms; the stock call inside it 120 ms and fails.
  await ingest(request, gateway.key, [
    { ...event("request", { route: "/orders", status: 502, durationMs: 400, requestId }), timestamp: new Date(end).toISOString() },
  ]);
  await ingest(request, stock.key, [
    { ...event("request", { route: "/stock", status: 503, durationMs: 120, requestId }), timestamp: new Date(end - 100).toISOString() },
    event("log", { level: "ERROR", message: `Stock database down ${id}`, requestId }, 5),
  ]);

  await page.goto(`/traces?serviceId=${gateway.id}&errors=1`);
  await page.getByRole("link", { name: new RegExp(`e2e-tgw-${id}`) }).click();
  await expect(page.getByRole("heading", { name: requestId })).toBeVisible();
  const rows = page.locator(".wf-row:not(.wf-head)");
  await expect(rows).toHaveCount(2);
  await expect(rows.nth(0)).toContainText(`e2e-tgw-${id}`);
  await expect(rows.nth(1)).toContainText(`e2e-tstock-${id}`);
  await rows.nth(1).click();
  await expect(page.locator(".detail")).toContainText(`e2e-tgw-${id}`); // called by the gateway
  await expect(page.getByText(`Stock database down ${id}`)).toBeVisible();

  await admin.disableService(gateway.id);
  await admin.disableService(stock.id);
});

test("a silence is scheduled for a service, then ended", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-sil-${runId()}`;
  const service = await admin.createServiceWithKey(name);

  await page.goto("/silences");
  await page.locator("form.card select").first().selectOption({ label: name });
  await page.getByLabel("Motif").fill("Migration E2E");
  await page.getByRole("button", { name: "Programmer" }).click();
  await expect(page.getByText("Silence programmé.")).toBeVisible();
  const row = page.getByRole("row").filter({ hasText: name });
  await expect(row).toContainText("Actif");
  await expect(row).toContainText("Migration E2E");

  await row.getByRole("button", { name: "Terminer" }).click();
  await expect(page.getByText("Silence terminé.")).toBeVisible();
  await expect(page.getByRole("row").filter({ hasText: name })).toContainText("Annulé");

  await admin.disableService(service.id);
});

test.describe("a new team's operations", () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test("on call, runbook, public status page and Slack secret", async ({ page, browser, request }) => {
    test.setTimeout(150_000);
    const id = runId();
    const orgName = `Ops E2E ${id}`;
    await page.goto("/");
    await page.getByRole("button", { name: "Créer une organisation" }).click();
    await page.getByLabel("Organisation").fill(orgName);
    await page.getByLabel("Nom complet").fill("Nadia Ops");
    await page.getByLabel("Email").fill(`ops-${id}@example.com`);
    await page.getByLabel("Mot de passe").fill("ops-password-e2e");
    await page.getByRole("button", { name: "Créer mon organisation" }).click();
    await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible();

    // On call: the administrator puts themselves in the rotation.
    await page.getByRole("link", { name: "Astreinte", exact: true }).click();
    await expect(page.getByText("Aucune rotation d'astreinte")).toBeVisible();
    await page.getByRole("combobox", { name: "Ajouter" }).selectOption({ label: "Nadia Ops" });
    await page.getByRole("button", { name: "Ajouter", exact: true }).click();
    await page.getByRole("button", { name: "Enregistrer" }).click();
    await expect(page.locator(".oncall-name")).toHaveText("Nadia Ops");

    // Runbook of the error rule.
    await page.getByRole("link", { name: "Règles d'alerte" }).click();
    const rule = page.locator("form.card").filter({ hasText: "Erreurs élevées" });
    await rule.getByLabel(/^Runbook/).fill("Vérifier le dernier déploiement\nRevenir en arrière");
    await expect(rule.getByText(/^2 étapes/)).toBeVisible();
    await rule.getByRole("button", { name: "Enregistrer" }).click();
    await expect(page.getByText(/Enregistré\. Pris en compte/).first()).toBeVisible();

    // A failing service opens an incident: the person on call is paged, the runbook is ticked.
    const headers = { "X-Requested-With": "IncidentRadar" };
    const created = await page.request.post("/api/services", {
      headers,
      data: { name: `boutique-${id}`, environment: "PRODUCTION", description: "" },
    });
    expect(created.status()).toBe(201);
    const serviceId = (await created.json()).id as number;
    const key = (await (await page.request.post(`/api/services/${serviceId}/keys`, { headers })).json()).key as string;
    await ingest(request, key, [
      event("heartbeat"),
      ...Array.from({ length: 40 }, (_, i) =>
        event("request", { route: "/checkout", status: i % 2 === 0 ? 500 : 200, durationMs: 30 }, 10),
      ),
    ]);
    let incidentId = 0;
    await expect
      .poll(
        async () => {
          const res = await page.request.get(`/api/incidents?open=true&serviceId=${serviceId}`);
          const list = (await res.json()) as { id: number }[];
          incidentId = list[0]?.id ?? 0;
          return incidentId;
        },
        { timeout: 60_000, intervals: [2_000] },
      )
      .toBeGreaterThan(0);

    await page.goto(`/incidents/${incidentId}`);
    const runbook = page.locator(".runbook");
    await expect(runbook).toContainText("0/2 étapes");
    await runbook.getByLabel("Vérifier le dernier déploiement").check();
    await expect(runbook).toContainText("1/2 étapes");
    await expect(runbook).toContainText("fait par Nadia Ops");
    await page.getByRole("tab", { name: /Timeline/ }).click();
    await expect(page.getByText("Runbook : étape 1 faite")).toBeVisible();
    await expect(page.getByText("Astreinte appelée : Nadia Ops")).toBeVisible({ timeout: 60_000 });

    // Public status page, then the Slack signing secret.
    await page.getByRole("link", { name: "Organisation", exact: true }).click();
    await page.getByLabel(/^Adresse/).fill(`ops-${id}`);
    await page.getByLabel("Publier").check();
    await page.getByRole("button", { name: "Mettre à jour la page" }).click();
    await expect(page.getByText("En ligne :")).toBeVisible();
    await page.getByLabel(/^Signing secret/).fill("slack-signing-secret-e2e");
    await page.getByRole("button", { name: "Enregistrer", exact: true }).click();
    await expect(page.getByText("Enregistré.").first()).toBeVisible();
    await page.reload();
    await expect(page.getByLabel(/^Signing secret/)).toHaveAttribute("placeholder", /Secret enregistré/);

    const visitor = await browser.newContext({ storageState: { cookies: [], origins: [] } });
    const publicPage = await visitor.newPage();
    await publicPage.goto(`/status/ops-${id}`);
    await expect(publicPage.getByText(orgName)).toBeVisible();
    await expect(publicPage.getByRole("status")).toContainText(/Panne en cours|dégradés/);
    await expect(publicPage.getByText(`boutique-${id}`).first()).toBeVisible();
    await expect(publicPage.locator(".uptime-day")).toHaveCount(30);
    await expect(publicPage.getByText("Nadia Ops")).toHaveCount(0); // no people on the public page
    await visitor.close();
  });
});
