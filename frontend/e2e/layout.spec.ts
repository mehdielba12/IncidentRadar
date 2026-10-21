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
