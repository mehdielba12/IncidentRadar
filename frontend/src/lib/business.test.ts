import { describe, expect, it } from "vitest";
import { describeTrigger } from "./incident";
import { formatMetric, metricChange, metricLabel } from "./business";

describe("business metrics", () => {
  it("formats values with their unit", () => {
    expect(metricLabel({ label: "", name: "orders" })).toBe("orders");
    expect(metricLabel({ label: "Commandes", name: "orders" })).toBe("Commandes");
    expect(formatMetric(null)).toBe("—");
    expect(formatMetric(4.25, "MAD")).toBe("4,25 MAD");
    expect(formatMetric(1234).replace(/\s/g, " ")).toBe("1 234");
  });

  it("compares with the day before", () => {
    expect(metricChange(4, 40)).toBeCloseTo(-0.9);
    expect(metricChange(4, 0)).toBeNull();
    expect(metricChange(null, 3)).toBeNull();
  });

  it("describes a drop", () => {
    expect(describeTrigger("CUSTOM", { kind: "METRIC_DROP", metric: "orders", drop: 0.9, value: 4, baseline: 40 }).replace(/\s/g, " ")).toBe(
      "orders en chute de 90 % : 4 contre 40 la veille à la même heure",
    );
  });
});
