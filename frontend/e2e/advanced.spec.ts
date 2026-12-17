import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

test("an uptime check is added and reports its state", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-up-${runId()}`;
  const service = await admin.createServiceWithKey(name);

  await page.goto("/uptime");
  await page.getByRole("button", { name: "Nouvelle vérification" }).first().click();
  const form = page.locator("form").filter({ hasText: "Texte attendu" });
  await form.locator("select").first().selectOption({ label: name });
  await form.getByLabel("Nom", { exact: true }).fill(`Accueil ${name}`);
  // The frontend, seen from the worker (private targets are allowed in the demo): its Compose name by default,
  // its service name on Kubernetes (E2E_UPTIME_URL, set by deploy/kind/deploy.sh).
  await form.getByLabel("URL", { exact: true }).fill(process.env.E2E_UPTIME_URL ?? "http://frontend:8080/");
  await form.getByLabel("Texte attendu dans la page").fill("IncidentRadar");
  await form.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByText("Vérification ajoutée")).toBeVisible();

  const card = page.locator(".uptime-card").filter({ hasText: `Accueil ${name}` });
  await expect(card).toContainText("En ligne", { timeout: 30_000 });
  await card.click();
  await expect(page.getByRole("heading", { name: `Accueil ${name}` })).toBeVisible();
  page.once("dialog", (d) => void d.accept());
  await page.getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByText("Vérification supprimée.")).toBeVisible();
  await admin.disableService(service.id);
});

test("errors with a stack trace are grouped, shown and triaged", async ({ page, request }) => {
  const admin = await adminApi(request);
  const id = runId();
  const service = await admin.createServiceWithKey(`e2e-err-${id}`);
  const trace = [
    `java.lang.IllegalStateException: Cart ${id} is locked`,
    "\tat java.base/java.util.Objects.requireNonNull(Objects.java:233)",
    `\tat com.e2e${id}.cart.CartService.checkout(CartService.java:77)`,
  ].join("\n");
  await ingest(request, service.key, [
    event("log", { level: "ERROR", message: `Checkout of cart 12 failed ${id}`, exceptionType: "java.lang.IllegalStateException", stackTrace: trace }),
    event("log", { level: "ERROR", message: `Checkout of cart 98 failed ${id}`, exceptionType: "java.lang.IllegalStateException", stackTrace: trace }),
  ]);

  await page.goto(`/errors?serviceId=${service.id}`);
  const row = page.locator(".error-row").filter({ hasText: `e2e${id}` });
  await expect(async () => {
    await page.reload();
    await expect(row).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 40_000 });
  await expect(row).toContainText("IllegalStateException");
  await expect(row).toContainText("2");
  await row.click();
  await expect(page.locator(".stack-trace .st-app")).toContainText(`com.e2e${id}.cart.CartService.checkout`);
  await page.getByRole("button", { name: "Marquer corrigée" }).click();
  await expect(page.getByText("Statut mis à jour.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Rouvrir" })).toBeVisible();
  await admin.disableService(service.id);
});

test("an administrator writes a custom rule", async ({ page }) => {
  const name = `Panier bloqué ${runId()}`;
  await page.goto("/rules");
  await page.getByRole("button", { name: "Nouvelle règle" }).first().click();
  const form = page.locator("form").filter({ hasText: "Texte dans les logs" });
  await form.getByRole("button", { name: "Route lente" }).click();
  await form.getByLabel("Nom", { exact: true }).fill(name);
  await form.getByLabel("Route", { exact: true }).fill("/api/cart/{id}");
  await form.getByLabel("p95 max. (ms)").fill("750");
  await form.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByText("Règle enregistrée.")).toBeVisible();

  const card = page.locator(".custom-rule").filter({ hasText: name });
  await expect(card).toContainText("Route lente");
  await expect(card).toContainText("p95 de /api/cart/{id} > 750 ms");
  page.once("dialog", (d) => void d.accept());
  await card.getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByText("Règle supprimée.")).toBeVisible();
  await expect(card).toHaveCount(0);
});

test("the assistant panel opens from every page and from the palette", async ({ page }) => {
  await page.goto("/incidents");
  await page.getByRole("button", { name: "Poser une question à l'assistant" }).click();
  const panel = page.getByRole("dialog", { name: "Assistant" });
  await expect(panel).toBeVisible();
  // With a configured key it proposes questions; without, it says so.
  await expect(panel.locator(".assistant-intro")).toContainText(/Posez une question|n'est pas configuré/);
  await panel.getByRole("button", { name: "Fermer" }).click();
  await expect(panel).toHaveCount(0);

  await page.keyboard.press("Control+k");
  await page.getByRole("dialog", { name: "Palette de commandes" }).locator("input").fill("assistant");
  await page.keyboard.press("Enter");
  await expect(page.getByRole("dialog", { name: "Assistant" })).toBeVisible();
});

test("business metrics are charted against the day before", async ({ page, request }) => {
  const admin = await adminApi(request);
  const name = `e2e-biz-${runId()}`;
  const service = await admin.createServiceWithKey(name);
  const day = 86_400;
  await ingest(request, service.key, [
    ...Array.from({ length: 5 }, () => event("metric", { name: "signups", value: 1 }, 60)),
    ...Array.from({ length: 9 }, () => event("metric", { name: "signups", value: 1 }, day + 60)),
  ]);

  await page.goto("/business");
  const card = page.locator(".business-card").filter({ hasText: name });
  await expect(card).toContainText("signups");
  await expect(card).toContainText("5");
  await card.click();
  await expect(page.getByRole("heading", { name: "signups" })).toBeVisible();
  await expect(page.getByText("même heure la veille : 9")).toBeVisible();
  await page.getByLabel("Nom affiché").fill("Inscriptions");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("heading", { name: "Inscriptions" })).toBeVisible();
  await admin.disableService(service.id);
});

test("a team composes its own dashboard", async ({ page }) => {
  const name = `Tableau E2E ${runId()}`;
  await page.goto("/dashboards");
  await page.getByLabel("Nom du tableau").fill(name);
  await page.getByRole("button", { name: "Créer un tableau" }).click();
  await expect(page.getByText("Ce tableau est vide")).toBeVisible();

  // Two widgets: open incidents, then a note.
  await page.getByRole("button", { name: "Ajouter un widget" }).click();
  const form = page.locator(".widget-form");
  await form.getByLabel("Widget").selectOption("INCIDENTS");
  await form.getByRole("button", { name: "Ajouter" }).click();
  await page.getByRole("button", { name: "Ajouter un widget" }).click();
  await form.getByLabel("Widget").selectOption("NOTE");
  await form.getByLabel("Titre (facultatif)").fill("Consignes");
  await form.getByLabel("Texte (Markdown)").fill("Appeler **l'astreinte** après 15 min.");
  await form.getByRole("button", { name: "Ajouter" }).click();

  // The note goes first, then the board is saved and read back.
  await page.getByRole("button", { name: "Déplacer « Consignes » avant" }).click();
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByText("Enregistré.")).toBeVisible();
  await page.reload();
  const titles = page.locator(".board .widget-card h2");
  await expect(titles).toHaveText(["Consignes", "Incidents ouverts"]);
  await expect(page.locator(".widget-note strong")).toHaveText("l'astreinte");

  await page.getByRole("link", { name: "← Tous les tableaux" }).click();
  await expect(page.locator(".board-link").filter({ hasText: name })).toContainText("2 widgets");
  await page.locator(".board-link").filter({ hasText: name }).click();
  await page.getByRole("button", { name: "Modifier" }).click();
  page.once("dialog", (d) => void d.accept());
  await page.getByRole("button", { name: "Supprimer le tableau" }).click();
  await expect(page.getByText("Tableau supprimé.")).toBeVisible();
  await expect(page.locator(".board-link").filter({ hasText: name })).toHaveCount(0);
});
