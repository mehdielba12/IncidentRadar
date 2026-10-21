import { expect, test } from "@playwright/test";
import { runId } from "./helpers";

test.describe("organizations", () => {
  test.use({ storageState: { cookies: [], origins: [] } }); // start logged out

  test("a team signs up, gets its own empty space, and configures it", async ({ page, request }) => {
    const id = runId();
    await page.goto("/");
    await page.getByRole("button", { name: "Créer une organisation" }).click();
    await page.getByLabel("Organisation").fill(`Équipe E2E ${id}`);
    await page.getByLabel("Nom complet").fill("Fondatrice E2E");
    await page.getByLabel("Email").fill(`founder-${id}@example.com`);
    await page.getByLabel("Mot de passe").fill("founder-password-e2e");
    await page.getByRole("button", { name: "Créer mon organisation" }).click();

    // Signed in as the administrator of the new organization, which sees none of the others' data.
    await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible();
    await expect(page.locator(".org-name")).toHaveText(`Équipe E2E ${id}`);
    await page.getByRole("link", { name: "Services", exact: true }).click();
    await expect(page.getByRole("heading", { name: "Services" })).toBeVisible();
    await expect(page.getByText("catalogue", { exact: true })).toHaveCount(0);
    await page.getByRole("link", { name: /^Incidents/ }).click();
    await expect(page.getByText("Erreurs élevées sur catalogue")).toHaveCount(0);

    // Its administrator renames it and sets where notifications go.
    await page.getByRole("link", { name: "Organisation", exact: true }).click();
    await page.getByLabel("Nom", { exact: true }).fill(`Équipe renommée ${id}`);
    await page.getByRole("button", { name: "Renommer" }).click();
    await expect(page.locator(".org-name")).toHaveText(`Équipe renommée ${id}`);
    await page.getByLabel(/Webhook/).fill("https://hooks.example.com/e2e");
    await page.getByLabel(/^Emails/).fill("astreinte@example.com");
    await page.getByRole("button", { name: "Enregistrer" }).click();
    await expect(page.getByText("Enregistré.").first()).toBeVisible();
    await page.reload();
    await expect(page.getByLabel(/Webhook/)).toHaveValue("https://hooks.example.com/e2e");

    // An API key for its CI: shown once, usable, revocable, and every step is in the audit log.
    await page.getByLabel("Nom de la clé").fill("CI E2E");
    await page.getByRole("button", { name: "Créer une clé" }).click();
    const key = (await page.locator(".notice code").textContent()) ?? "";
    expect(key).toMatch(/^irk_/);
    const headers = { Authorization: `Bearer ${key}` };
    expect((await request.get("/api/incidents", { headers })).status()).toBe(200);
    page.once("dialog", (dialog) => void dialog.accept());
    await page.getByRole("button", { name: "Révoquer" }).click();
    await expect(page.getByText("Révoquée", { exact: true })).toBeVisible();
    expect((await request.get("/api/incidents", { headers })).status()).toBe(401);
    await page.getByRole("link", { name: "Journal d'audit" }).click();
    await expect(page.getByText("Clé API créée")).toBeVisible();
    await expect(page.getByText("Clé API révoquée")).toBeVisible();
  });
});
