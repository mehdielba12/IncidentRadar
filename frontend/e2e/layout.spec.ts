import { expect, test } from "@playwright/test";

// Run by the "tablet" project (and the desktop one): the specification asks for an interface usable
// on computers and tablets. No page may scroll horizontally.
for (const path of ["/", "/incidents", "/map", "/slo", "/logs", "/rules", "/services", "/users"]) {
  test(`no horizontal scroll on ${path}`, async ({ page }) => {
    await page.goto(path);
    await expect(page.locator("main h1")).toBeVisible();
    await page.waitForLoadState("networkidle");
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(0);
  });
}

test.describe("on a phone", () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test("the navigation folds behind a menu button", async ({ page }) => {
    await page.goto("/");
    const menu = page.getByRole("button", { name: "Menu" });
    await expect(page.getByRole("link", { name: /^Incidents/ })).toBeHidden();
    await menu.click();
    await expect(menu).toHaveAttribute("aria-expanded", "true");
    await page.getByRole("link", { name: /^Incidents/ }).click();
    await expect(page.getByRole("heading", { name: "Incidents", exact: true })).toBeVisible();
    await expect(page.getByRole("link", { name: "Carte des services" })).toBeHidden();
  });
});
