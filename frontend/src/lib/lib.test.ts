import { describe, expect, it } from "vitest";
import type { ServiceOverview } from "../api/types";
import { withQuery } from "../api/client";
import { formatAgo, formatCountdown, formatMs, formatPercent } from "./format";
import { healthOf } from "./health";
import { midnights, rangeOf } from "./period";

const NOW = Date.parse("2026-10-09T12:00:00Z");

function service(overrides: Partial<ServiceOverview>): ServiceOverview {
  return {
    serviceId: 1,
    name: "commandes",
    environment: "PRODUCTION",
    active: true,
    requestCount: 100,
    errorCount: 0,
    errorRate: 0,
    p95Ms: 120,
    lastHeartbeat: new Date(NOW - 10_000).toISOString(),
    openIncidents: 0,
    ...overrides,
  };
}

describe("healthOf", () => {
  it("never reports a service without data as healthy", () => {
    expect(healthOf(service({ requestCount: 0, errorRate: null, p95Ms: null, lastHeartbeat: null }), NOW)).toBe(
      "nodata",
    );
  });

  it("reports a lost signal when the last heartbeat is older than 60 s", () => {
    expect(healthOf(service({ lastHeartbeat: new Date(NOW - 61_000).toISOString() }), NOW)).toBe("silent");
  });

  it("is degraded above 5 % of 5xx or a p95 above 1 s, with at least 20 requests", () => {
    expect(healthOf(service({ errorRate: 0.06 }), NOW)).toBe("degraded");
    expect(healthOf(service({ p95Ms: 1500 }), NOW)).toBe("degraded");
    expect(healthOf(service({ requestCount: 10, errorRate: 0.5 }), NOW)).toBe("ok");
  });

  it("is ok otherwise, and disabled services are labelled as such", () => {
    expect(healthOf(service({}), NOW)).toBe("ok");
    expect(healthOf(service({ active: false }), NOW)).toBe("disabled");
  });
});

describe("format", () => {
  it("shows missing values as a dash, not as zero", () => {
    expect(formatPercent(null)).toBe("—");
    expect(formatMs(null)).toBe("—");
  });

  it("formats ratios and durations", () => {
    expect(formatPercent(0.1).replace(/\s/g, " ")).toBe("10 %");
    expect(formatPercent(0.0004)).toBe("< 0,1 %");
    expect(formatMs(95.05)).toBe("95 ms");
    expect(formatMs(1500).replace(/\s/g, " ")).toBe("1,5 s");
  });

  it("formats relative times", () => {
    expect(formatAgo(new Date(NOW - 12_000).toISOString(), NOW)).toBe("il y a 12 s");
    expect(formatAgo(new Date(NOW - 5 * 60_000).toISOString(), NOW)).toBe("il y a 5 min");
    expect(formatAgo(null, NOW)).toBe("jamais");
  });
});

describe("rangeOf", () => {
  it("ends now and spans the period", () => {
    const { from, to } = rangeOf("15m", NOW);
    expect(to).toBe("2026-10-09T12:00:00.000Z");
    expect(from).toBe("2026-10-09T11:45:00.000Z");
  });
});

describe("withQuery", () => {
  it("skips empty parameters and encodes values", () => {
    expect(withQuery("/api/logs", { q: "a b", level: "", page: 0, serviceId: undefined })).toBe(
      "/api/logs?q=a+b&page=0",
    );
  });
});

describe("formatCountdown", () => {
  it("shows minutes and seconds, rounded up, never negative", () => {
    expect(formatCountdown(65)).toBe("1:05");
    expect(formatCountdown(0.2)).toBe("0:01");
    expect(formatCountdown(-3)).toBe("0:00");
  });
});

describe("midnights", () => {
  it("gives one tick per local midnight, thinned out to ten at most", () => {
    const start = new Date(2026, 9, 14, 17, 45).getTime();
    const week = midnights(start, start + 7 * 86_400_000);
    expect(week).toHaveLength(7);
    expect(new Date(week[0]!).getHours()).toBe(0);
    expect(new Date(week[0]!).getDate()).toBe(15);
    expect(midnights(start, start + 30 * 86_400_000).length).toBeLessThanOrEqual(10);
  });
});
