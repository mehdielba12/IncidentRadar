import { describe, expect, it } from "vitest";
import { describeTrigger, formatThreshold, incidentTitle } from "./incident";

const normalize = (s: string) => s.replace(/\s/g, " ");

describe("describeTrigger", () => {
  it("describes a fast error budget burn", () => {
    expect(
      normalize(
        describeTrigger("SLO_BURN", { burnRate: 20, shortBurnRate: 31.42, objective: 0.995, threshold: 14.4 }),
      ),
    ).toBe(
      "Budget d'erreurs consommé 20 fois trop vite sur la fenêtre (31,4 fois sur la fin), objectif 99,5 % (seuil × 14,4)",
    );
  });

  it("describes each rule with its measured values and threshold", () => {
    expect(
      normalize(describeTrigger("HIGH_ERROR_RATE", { requests: 197, errors: 17, errorRate: 0.0863, threshold: 0.05 })),
    ).toBe("8,6 % de réponses 5xx sur 197 requêtes (seuil 5 %)");
    expect(normalize(describeTrigger("HIGH_LATENCY", { requests: 150, p95Ms: 1235, thresholdMs: 1000 }))).toBe(
      "p95 de 1,24 s sur 150 requêtes (seuil 1 s)",
    );
    expect(describeTrigger("SILENT_SERVICE", { silentSeconds: 95, thresholdSeconds: 60 })).toBe(
      "Aucun heartbeat depuis 95 s (seuil 60 s)",
    );
  });

  it("describes statistical anomalies against the service's usual level", () => {
    expect(
      normalize(
        describeTrigger("ANOMALY", { signal: "latency", p95Ms: 412, baselineP95Ms: 104, zScore: 8.43, threshold: 3 }),
      ),
    ).toBe("p95 de 412 ms contre 104 ms habituellement (8,4 écarts-types)");
    expect(
      normalize(
        describeTrigger("ANOMALY", {
          signal: "traffic",
          requestsPerMinute: 3,
          baselineRequestsPerMinute: 30.2,
          zScore: 9,
        }),
      ),
    ).toBe("Trafic de 3 requêtes/min contre 30 habituellement (9 écarts-types)");
  });

  it("does not break on missing values", () => {
    expect(describeTrigger("HIGH_ERROR_RATE", {})).toContain("—");
  });
});

describe("formatThreshold", () => {
  it("uses the unit of the rule", () => {
    expect(normalize(formatThreshold("HIGH_ERROR_RATE", 0.05))).toBe("5 %");
    expect(normalize(formatThreshold("HIGH_LATENCY", 1000))).toBe("1 s");
    expect(formatThreshold("SILENT_SERVICE", 60)).toBe("60 s");
  });

  it("describes custom rules with their own name", () => {
    expect(incidentTitle({ ruleType: "CUSTOM", serviceName: "paiements", ruleName: "Timeout paiement" })).toBe(
      "Timeout paiement sur paiements",
    );
    expect(incidentTitle({ ruleType: "CUSTOM", serviceName: "paiements", title: "OOM sur paiements" })).toBe("OOM sur paiements");
    expect(describeTrigger("CUSTOM", { kind: "LOG_PATTERN", matches: 9, pattern: "failed", lastMessage: "Payment failed" })).toBe(
      "9 logs contenant « failed » (dernier : Payment failed)",
    );
    expect(describeTrigger("CUSTOM", { kind: "NEW_ERROR", newErrors: 1, title: "NPE", regression: 0 })).toBe("Nouvelle erreur : NPE");
  });
});
