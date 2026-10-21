import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";
import { adminApi, runId } from "./helpers";

/**
 * WCAG 2.1 AA checks (axe-core) on every main page, in both themes. Serious and critical violations fail the
 * test; the report lists each one with the element concerned.
 */
// Entrance animations fade content in: audit the settled page, as users read it.
test.use({ reducedMotion: "reduce" });

const PAGES = [
  "/",
  "/incidents",
  "/map",
  "/slo",
  "/logs",
  "/errors",
  "/traces",
  "/uptime",
  "/business",
  "/rules",
  "/reports",
  "/silences",
  "/oncall",
  "/services",
  "/users",
  "/organization",
  "/audit",
  "/dashboards",
  "/profile",
];

async function audit(page: Page) {
  const results = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"])
    // React Flow's own canvas markup (third-party, not interactive content of ours).
    .exclude(".react-flow__renderer")
    .analyze();
  return results.violations
    .filter((v) => v.impact === "serious" || v.impact === "critical")
    .map((v) => `${v.id}: ${v.help} — ${v.nodes.map((n) => n.target.join(" ")).join(", ")}`);
}

for (const theme of ["light", "dark"] as const) {
  test.describe(`accessibility (${theme})`, () => {
    test.use({ colorScheme: theme });

    for (const path of PAGES) {
      test(`${path} has no serious violation`, async ({ page }) => {
        await page.goto(path);
        await expect(page.locator(".page")).toBeVisible();
        await page.waitForLoadState("networkidle");
        expect(await audit(page)).toEqual([]);
      });
    }

    test("a custom dashboard with every kind of widget has no serious violation", async ({ page, request }) => {
      const admin = await adminApi(request);
      const service = await admin.createServiceWithKey(`e2e-board-${runId()}`);
      const widget = (id: string, type: string, extra: object = {}) => ({ id, type, width: 1, ...extra });
      const created = await page.request.post("/api/dashboards", {
        headers: { "X-Requested-With": "IncidentRadar" },
        data: {
          name: `Accessibilité ${theme}`,
          widgets: [
            widget("chart", "SERVICE_CHART", { serviceId: service.id, metric: "errorRate", width: 2 }),
            widget("incidents", "INCIDENTS"),
            widget("uptime", "UPTIME"),
            widget("slo", "SLO", { serviceId: service.id }),
            widget("note", "NOTE", { text: "**Astreinte** : voir le runbook." }),
          ],
        },
      });
      expect(created.status()).toBe(201);
      await page.goto(`/dashboards/${(await created.json()).id}?edit=1`);
      await expect(page.locator(".board-item")).toHaveCount(5);
      await page.waitForLoadState("networkidle");
      expect(await audit(page)).toEqual([]);
      await admin.disableService(service.id);
    });
  });
}

test.describe("accessibility (signed out)", () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test("the login page has no serious violation", async ({ page }) => {
    await page.goto("/");
    await expect(page.getByRole("button", { name: "Se connecter" })).toBeVisible();
    expect(await audit(page)).toEqual([]);
  });

  test("a status page has no serious violation", async ({ page }) => {
    await page.goto("/status/no-such-page");
    await expect(page.locator(".status-banner")).toBeVisible();
    expect(await audit(page)).toEqual([]);
  });
});
