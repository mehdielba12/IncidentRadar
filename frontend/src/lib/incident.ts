import type { Incident, IncidentStatus, RuleType, Severity } from "../api/types";
import { t } from "../i18n";
import { formatCount, formatMs, formatNumber, formatPercent } from "./format";

export function statusLabel(status: IncidentStatus): string {
  return t(`status.${status}` as const);
}

export function severityLabel(severity: Severity): string {
  return t(`severity.${severity}` as const);
}

/** A rule's name in the interface language (the stored name is the default organization's French one). */
export function ruleName(type: RuleType): string {
  return t(`ruleName.${type}` as const);
}

/** The incident's title in the interface language, rebuilt from its rule and service. */
export function incidentTitle(incident: Pick<Incident, "ruleType" | "serviceName">): string {
  return t(`ruleTitle.${incident.ruleType}` as const, { service: incident.serviceName });
}

/** Human-readable threshold of a rule, in the unit of its type. */
export function formatThreshold(type: RuleType, threshold: number): string {
  switch (type) {
    case "HIGH_ERROR_RATE":
      return formatPercent(threshold);
    case "HIGH_LATENCY":
      return formatMs(threshold);
    case "SILENT_SERVICE":
      return `${formatCount(threshold)} s`;
    case "ANOMALY":
      return `${formatCount(threshold)} ${t("unit.stddev")}`;
    case "SLO_BURN":
      return `× ${formatCount(threshold)}`;
    case "UPTIME":
      return t("unit.failures", { count: threshold });
  }
}

/** One sentence describing the measured values that triggered the incident. */
export function describeTrigger(type: RuleType, values: Record<string, number | string | unknown>): string {
  const num = (key: string) => (typeof values[key] === "number" ? (values[key] as number) : null);
  switch (type) {
    case "HIGH_ERROR_RATE":
      return t("trigger.HIGH_ERROR_RATE", {
        rate: formatPercent(num("errorRate")),
        requests: formatCount(num("requests") ?? 0),
        threshold: formatPercent(num("threshold")),
      });
    case "HIGH_LATENCY":
      return t("trigger.HIGH_LATENCY", {
        p95: formatMs(num("p95Ms")),
        requests: formatCount(num("requests") ?? 0),
        threshold: formatMs(num("thresholdMs")),
      });
    case "SILENT_SERVICE":
      return t("trigger.SILENT_SERVICE", {
        silent: formatCount(num("silentSeconds") ?? 0),
        threshold: formatCount(num("thresholdSeconds") ?? 0),
      });
    case "ANOMALY": {
      const z = formatNumber(num("zScore") ?? 0);
      if (values.signal === "traffic") {
        return t("trigger.ANOMALY.traffic", {
          rate: formatCount(Math.round(num("requestsPerMinute") ?? 0)),
          baseline: formatCount(Math.round(num("baselineRequestsPerMinute") ?? 0)),
          z,
        });
      }
      return t("trigger.ANOMALY.latency", { p95: formatMs(num("p95Ms")), baseline: formatMs(num("baselineP95Ms")), z });
    }
    case "SLO_BURN": {
      const rate = (key: string) => formatNumber(num(key) ?? 0);
      return t("trigger.SLO_BURN", {
        burn: rate("burnRate"),
        short: rate("shortBurnRate"),
        objective: formatObjective(num("objective")),
        threshold: rate("threshold"),
      });
    }
    case "UPTIME":
      return t("trigger.UPTIME", {
        checks: String(values.checks ?? "?"),
        count: num("consecutiveFailures") ?? 0,
        error: String(values.lastError || t("common.none")),
      });
  }
}

/** "99,5 %" — objectives keep their decimals, unlike error rates. */
export function formatObjective(objective: number | null): string {
  if (objective === null) return "—";
  return `${formatNumber(objective * 100, 3)} %`;
}

export function isOpen(incident: Pick<Incident, "status">): boolean {
  return incident.status !== "RESOLVED";
}
