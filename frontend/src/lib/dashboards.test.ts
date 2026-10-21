import { describe, expect, it } from "vitest";
import type { DashboardWidget } from "../api/types";
import { moveWidget, needsService, newWidgetId, widgetTitle } from "./dashboards";

const widget = (over: Partial<DashboardWidget>): DashboardWidget => ({
  id: "a",
  type: "INCIDENTS",
  title: null,
  serviceId: null,
  metric: null,
  text: null,
  width: 1,
  ...over,
});
const names = (id: number) => (id === 7 ? "paiements" : undefined);

describe("custom dashboards", () => {
  it("moves a widget, clamping the target to the list", () => {
    expect(moveWidget(["a", "b", "c"], 0, 2)).toEqual(["b", "c", "a"]);
    expect(moveWidget(["a", "b", "c"], 2, 0)).toEqual(["c", "a", "b"]);
    expect(moveWidget(["a", "b", "c"], 1, 9)).toEqual(["a", "c", "b"]);
    expect(moveWidget(["a", "b", "c"], 0, -1)).toEqual(["a", "b", "c"]);
  });

  it("titles a widget after what it shows unless the team named it", () => {
    expect(widgetTitle(widget({ type: "SERVICE_CHART", serviceId: 7, metric: "errorRate" }), names)).toBe(
      "Taux d'erreurs 5xx · paiements",
    );
    expect(widgetTitle(widget({ type: "BUSINESS_METRIC", serviceId: 7, metric: "orders" }), names)).toBe("orders · paiements");
    expect(widgetTitle(widget({ type: "BUSINESS_METRIC", serviceId: 7, metric: "orders" }), names, () => "Commandes")).toBe(
      "Commandes · paiements",
    );
    expect(widgetTitle(widget({ type: "INCIDENTS" }), names)).toBe("Incidents ouverts");
    expect(widgetTitle(widget({ type: "UPTIME", title: "  Sites publics " }), names)).toBe("Sites publics");
    expect(widgetTitle(widget({ type: "NOTE", text: "x" }), names)).toBe("");
  });

  it("knows which widgets need a service and makes ids the API accepts", () => {
    expect(needsService("SLO")).toBe(true);
    expect(needsService("UPTIME")).toBe(false);
    expect(newWidgetId()).toMatch(/^[a-z0-9]+$/);
  });
});
