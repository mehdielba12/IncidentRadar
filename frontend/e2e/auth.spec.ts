import { expect, test } from "@playwright/test";
import { adminApi } from "./helpers";

test.describe("authentication", () => {
  test.use({ storageState: { cookies: [], origins: [] } }); // start logged out

  test("a wrong password shows an error without saying whether the account exists", async ({ page }) => {
    await page.goto("/");
    await page.getByLabel("Email").fill("nobody-e2e@example.com");
    await page.getByLabel("Mot de passe").fill("not-the-password");
    await page.getByRole("button", { name: "Se connecter" }).click();
    await expect(page.getByRole("alert")).toHaveText("Email ou mot de passe incorrect.");
  });

  // A dedicated account: logging out revokes every session of that account, the admin's must survive.
  test("the session is an HttpOnly cookie that page scripts cannot read", async ({ page, context, request }) => {
    const password = "developer-password-e2e";
    const email = await (await adminApi(request)).createUser("DEVELOPER", password);
    await page.goto("/");
    await page.getByLabel("Email").fill(email);
    await page.getByLabel("Mot de passe").fill(password);
    await page.getByRole("button", { name: "Se connecter" }).click();
    await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible();

    const cookie = (await context.cookies()).find((c) => c.name === "ir_session");
    expect(cookie?.httpOnly).toBe(true);
    expect(cookie?.sameSite).toBe("Strict");
    expect(await page.evaluate(() => document.cookie)).not.toContain("ir_session");
    expect(await page.evaluate(() => Object.keys(sessionStorage).length + Object.keys(localStorage).length)).toBe(0);

    // The session survives a reload, and logging out ends it.
    await page.reload();
    await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible();
    await page.getByRole("button", { name: "Se déconnecter" }).click();
    await expect(page.getByRole("button", { name: "Se connecter" })).toBeVisible();
    await page.reload();
    await expect(page.getByRole("button", { name: "Se connecter" })).toBeVisible();
  });
});
