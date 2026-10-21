import { describe, expect, it } from "vitest";
import type { SloStatus } from "../api/types";
import { budgetLevel, describeBudget, exhaustionHours } from "./slo";

const slo = (overrides: Partial<SloStatus>): SloStatus => ({
  serviceId: 1,
  serviceName: "paiements",
  objective: 0.99,
  windowDays: 28,
  requests: 2000,
  errors: 10,
  availability: 0.995,
  budgetRemaining: 0.5,
  burnRateLastHour: 5,
  ...overrides,
});

describe("SLO helpers", () => {
  it("colours the remaining budget", () => {
    expect(budgetLevel(0.8)).toBe("ok");
    expect(budgetLevel(0.2)).toBe("degraded");
    expect(budgetLevel(-0.1)).toBe("silent");
    expect(budgetLevel(null)).toBe("nodata");
  });

  it("states the budget in requests", () => {
    expect(describeBudget(slo({})).replace(/\s/g, " ")).toBe("10 échecs sur 20 autorisés");
    expect(describeBudget(slo({ requests: 0 }))).toBe("aucune requête sur la fenêtre");
  });

  it("estimates when the budget runs out at the current pace", () => {
    // Half of a 28-day budget, burning 5 times too fast: 28 × 24 × 0.5 / 5 = 67.2 h.
    expect(exhaustionHours(slo({}))).toBeCloseTo(67.2);
    expect(exhaustionHours(slo({ burnRateLastHour: 0 }))).toBeNull();
    expect(exhaustionHours(slo({ budgetRemaining: -0.2 }))).toBe(0);
  });
});
