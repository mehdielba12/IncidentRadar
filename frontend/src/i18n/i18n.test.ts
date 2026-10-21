import { afterEach, describe, expect, it } from "vitest";
import { describeTrigger, incidentTitle } from "../lib/incident";
import { formatAgo, formatPercent } from "../lib/format";
import { en } from "./en";
import { fr } from "./fr";
import { setLang, t } from "./index";

describe("i18n", () => {
  afterEach(() => setLang("fr"));

  it("has the same keys and placeholders in both languages", () => {
    const placeholders = (s: string) => [...s.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
    for (const key of Object.keys(fr) as (keyof typeof fr)[]) {
      expect(en[key], key).toBeTruthy();
      expect(new Set(placeholders(en[key])), key).toEqual(new Set(placeholders(fr[key])));
      expect(en[key].includes("||"), key).toBe(fr[key].includes("||"));
    }
  });

  it("chooses singular or plural by count, with each language's rule", () => {
    expect(t("logs.results", { count: 0 })).toBe("0 résultat");
    expect(t("logs.results", { count: 2 })).toBe("2 résultats");
    setLang("en");
    expect(t("logs.results", { count: 0 })).toBe("0 results");
    expect(t("logs.results", { count: 1 })).toBe("1 result");
  });

  it("translates formatted values and rebuilt titles", () => {
    setLang("en");
    expect(formatPercent(0.086)).toBe("8.6 %");
    expect(formatAgo(new Date(Date.now() - 12_000).toISOString())).toBe("12 s ago");
    expect(incidentTitle({ ruleType: "HIGH_LATENCY", serviceName: "catalogue" })).toBe("High p95 latency on catalogue");
    expect(describeTrigger("HIGH_ERROR_RATE", { errorRate: 0.086, requests: 197, threshold: 0.05 })).toBe(
      "8.6 % of 5xx responses over 197 requests (threshold 5 %)",
    );
  });
});
