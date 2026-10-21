import { describe, expect, it } from "vitest";
import type { Replay, ServiceMinute } from "../api/types";
import { edgeFailing, frameState, layout, minuteHealth, propagation } from "./topology";

const edge = (callerId: number, calleeId: number) => ({ callerId, calleeId, calls: 10, failedCalls: 0 });

function minute(serviceId: number, overrides: Partial<ServiceMinute> = {}): ServiceMinute {
  return { serviceId, requests: 60, errors: 0, errorRate: 0, p95Ms: 40, heartbeats: 4, ...overrides };
}

describe("layout", () => {
  it("places callers left of the services they call", () => {
    // gateway → commandes → catalogue, gateway → catalogue
    const p = layout([1, 2, 3], [edge(1, 2), edge(2, 3), edge(1, 3)]);
    expect(p.get(1)!.x).toBeLessThan(p.get(2)!.x);
    expect(p.get(2)!.x).toBeLessThan(p.get(3)!.x);
  });

  it("puts isolated services on their own row", () => {
    const p = layout([1, 2, 3], [edge(1, 2)]);
    expect(p.get(3)!.y).toBeGreaterThan(p.get(1)!.y);
  });

  it("wraps many isolated services over several rows instead of one long line", () => {
    const ids = [1, 2, 3, 4, 5, 6, 7, 8, 9];
    const p = layout(ids, [edge(1, 2)]);
    const xs = new Set(ids.slice(2).map((id) => p.get(id)!.x));
    expect(xs.size).toBe(3);
    expect(Math.max(...ids.map((id) => p.get(id)!.y))).toBeGreaterThan(p.get(3)!.y);
  });

  it("survives services calling each other", () => {
    const p = layout([1, 2], [edge(1, 2), edge(2, 1)]);
    expect(p.size).toBe(2);
  });
});

describe("minuteHealth", () => {
  it("uses the dashboard thresholds", () => {
    expect(minuteHealth(minute(1), true)).toBe("ok");
    expect(minuteHealth(minute(1, { errors: 6, errorRate: 0.1 }), true)).toBe("degraded");
    expect(minuteHealth(minute(1, { p95Ms: 1500 }), true)).toBe("degraded");
  });

  it("does not judge a few requests", () => {
    expect(minuteHealth(minute(1, { requests: 2, errors: 2, errorRate: 1 }), true)).toBe("ok");
  });

  it("tells a lost signal from a service that never sent one", () => {
    const quiet = minute(1, { requests: 0, heartbeats: 0, errorRate: null, p95Ms: null });
    expect(minuteHealth(quiet, true)).toBe("silent");
    expect(minuteHealth(quiet, false)).toBe("nodata");
  });
});

describe("replay", () => {
  const t0 = Date.parse("2026-10-10T20:00:00Z");
  const at = (min: number) => new Date(t0 + min * 60_000).toISOString();
  const failing = { errors: 20, errorRate: 0.33 };
  const replay: Replay = {
    incidentId: 7,
    from: at(0),
    to: at(3),
    services: [
      { id: 1, name: "commandes" },
      { id: 2, name: "catalogue" },
    ],
    edges: [edge(1, 2)],
    frames: [
      { time: at(0), services: [minute(1), minute(2)] },
      { time: at(1), services: [minute(1), minute(2, failing)] },
      { time: at(2), services: [minute(1, failing), minute(2, failing)] },
    ],
    incidents: [
      { id: 7, serviceId: 2, title: "Erreurs catalogue", ruleType: "HIGH_ERROR_RATE", severity: "CRITICAL", firstDetectedAt: at(1.5), resolvedAt: null },
    ],
    deployments: [{ serviceId: 2, version: "1.4.0", time: at(0.5) }],
  };

  it("shows the failure spreading from the called service to its caller", () => {
    expect(propagation(replay).map((p) => p.name)).toEqual(["catalogue", "commandes"]);
    expect(edgeFailing(replay.edges[0]!, frameState(replay, 1).health)).toBe(false);
    expect(edgeFailing(replay.edges[0]!, frameState(replay, 2).health)).toBe(true);
  });

  it("puts a called service before its caller when both fail in the same minute", () => {
    const sameMinute: Replay = {
      ...replay,
      services: [
        { id: 1, name: "a-gateway" },
        { id: 2, name: "z-stock" },
      ],
      frames: [{ time: at(0), services: [minute(1, failing), minute(2, failing)] }],
    };
    expect(propagation(sameMinute).map((p) => p.name)).toEqual(["z-stock", "a-gateway"]);
  });

  it("captions each minute with what happened and the incidents open", () => {
    expect(frameState(replay, 0).events).toEqual(["Déploiement de la version 1.4.0 sur catalogue"]);
    expect(frameState(replay, 1).events).toEqual(["Incident #7 ouvert : Taux d'erreurs 5xx élevé sur catalogue"]);
    expect(frameState(replay, 0).openIncidents.size).toBe(0);
    expect(frameState(replay, 2).openIncidents.get(2)).toHaveLength(1);
  });
});
