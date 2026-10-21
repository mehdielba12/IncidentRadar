import { expect, test } from "@playwright/test";
import { adminApi, event, ingest, runId } from "./helpers";

/**
 * Two applications that never declared their dependency: a gateway calls a stock service with the same
 * request ids. The map draws gateway → stock, and the incident of the failing stock replays its spread.
 */
test("the service map is discovered from request ids and the incident replays on it", async ({ page, request }) => {
  test.slow();
  const admin = await adminApi(request);
  const id = runId();
  const gateway = await admin.createServiceWithKey(`e2e-gw-${id}`);
  const stock = await admin.createServiceWithKey(`e2e-stock-${id}`);

  // 30 orders, one every 300 ms: stock answers in 30 ms inside a 60 ms gateway request (which starts
  // 10 ms earlier). Half of the stock calls fail. Timestamps are the end of each request.
  const base = Date.now() - 20_000;
  const at = (ms: number) => new Date(base + ms).toISOString();
  const calls = Array.from({ length: 30 }, (_, i) => ({ requestId: `${id}-${i}`, failed: i % 2 === 0, start: i * 300 }));
  const request_ = (route: string, status: number, durationMs: number, requestId: string, end: number) => ({
    ...event("request", { route, status, durationMs, requestId }),
    timestamp: at(end),
  });
  await ingest(request, stock.key, [
    event("heartbeat"),
    ...calls.map((c) => request_("/stock", c.failed ? 503 : 200, 30, c.requestId, c.start + 10 + 30)),
  ]);
  await ingest(request, gateway.key, [
    event("heartbeat"),
    ...calls.map((c) => request_("/orders", c.failed ? 502 : 201, 60, c.requestId, c.start + 60)),
  ]);

  await page.goto("/map");
  await expect(page.getByTestId(`map-node-e2e-gw-${id}`)).toBeVisible();
  await expect(page.getByTestId(`map-node-e2e-stock-${id}`)).toBeVisible();
  // Scoped to this run's edge (services of earlier runs stay on the map for the period). Calls timestamped in a
  // minute already rolled up are counted by the next rollup (every minute), and the map refreshes every 15 s.
  await expect(page.getByTestId(`rf__edge-${gateway.id}-${stock.id}`)).toContainText("30 appels, 15 en échec", {
    timeout: 90_000,
  });

  const incident = await admin.waitForOpenIncident(stock.id);
  await page.goto(`/incidents/${incident.id}?tab=replay`);
  await expect(page.getByRole("heading", { name: "Replay de la panne" })).toBeVisible();
  await expect(page.getByTestId("propagation")).toContainText(`e2e-stock-${id}`);
  // Back to the first minute, then play: the minutes advance on their own.
  await page.getByLabel("Minute du replay").fill("0");
  const first = await page.getByTestId("replay-time").textContent();
  await page.getByRole("button", { name: "Lecture" }).click();
  await expect(page.getByRole("button", { name: "Pause" })).toBeVisible();
  await expect(page.getByTestId("replay-time")).not.toHaveText(first!);

  await admin.disableService(gateway.id);
  await admin.disableService(stock.id);
});
