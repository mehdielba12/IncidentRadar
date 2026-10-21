import type { SloStatus } from "../api/types";
import { t } from "../i18n";

export type BudgetLevel = "ok" | "degraded" | "silent" | "nodata";

/** Colour of a budget, reusing the health badge styles: green above half, orange until exhausted, then red. */
export function budgetLevel(remaining: number | null): BudgetLevel {
  if (remaining === null) return "nodata";
  if (remaining > 0.5) return "ok";
  if (remaining > 0) return "degraded";
  return "silent";
}

/** "8 échecs sur 20 autorisés" — the budget in requests, which is what it means concretely. */
export function describeBudget(slo: SloStatus): string {
  if (slo.objective === null || slo.requests === 0) return t("slo.budgetNoRequests");
  const allowed = Math.floor((1 - slo.objective) * slo.requests);
  return t("slo.budgetFailures", { count: slo.errors }) + t("slo.budgetAllowed", { count: allowed });
}

/** How long the remaining budget lasts at the current burn rate; null when it is not burning. */
export function exhaustionHours(slo: SloStatus): number | null {
  if (slo.budgetRemaining === null || slo.burnRateLastHour === null || slo.burnRateLastHour <= 0) return null;
  if (slo.budgetRemaining <= 0) return 0;
  // At burn rate 1 the whole budget lasts the window; the remaining share lasts proportionally less.
  return (slo.budgetRemaining * slo.windowDays * 24) / slo.burnRateLastHour;
}
