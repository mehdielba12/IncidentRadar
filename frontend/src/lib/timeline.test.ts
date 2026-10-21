import { describe, expect, it } from "vitest";
import type { Timeline } from "../api/types";
import { buildTimeline } from "./timeline";

const timeline = {
  detail: {
    incident: {} as Timeline["detail"]["incident"],
    events: [
      { id: 1, type: "DETECTED", authorId: null, authorName: null, payload: {}, createdAt: "2026-10-10T10:05:00Z" },
      {
        id: 2,
        type: "STATUS_CHANGED",
        authorId: 7,
        authorName: "Sara",
        payload: { from: "OPEN", to: "RESOLVED" },
        createdAt: "2026-10-10T10:20:00Z",
      },
    ],
  },
  from: "2026-10-10T09:35:00Z",
  to: "2026-10-10T10:25:00Z",
  metrics: { serviceId: 1, from: "", to: "", bucketSeconds: 60, buckets: [] },
  deployments: [
    {
      deployment: {
        id: 3,
        serviceId: 1,
        serviceName: "catalogue",
        timestamp: "2026-10-10T09:58:00Z",
        version: "1.4.0",
        description: "",
      },
      minutesBeforeDetection: 7,
    },
  ],
  logs: [
    {
      id: 4,
      serviceId: 1,
      serviceName: "catalogue",
      eventId: "x",
      timestamp: "2026-10-10T10:04:30Z",
      level: "ERROR",
      message: "Pool exhausted",
      requestId: "r-1",
      receivedAt: "2026-10-10T10:04:31Z",
    },
  ],
  logsTruncated: false,
} satisfies Timeline;

const ALL = { event: true, deployment: true, log: true };

describe("buildTimeline", () => {
  it("merges history, deployments and logs in chronological order", () => {
    expect(buildTimeline(timeline, ALL).map((i) => i.title)).toEqual([
      "Déploiement de la version 1.4.0",
      "Pool exhausted",
      "Incident ouvert : condition de la règle satisfaite",
      "Statut : Ouvert → Résolu",
    ]);
  });

  it("flags a deployment shortly before detection as a hint and names the authors", () => {
    const items = buildTimeline(timeline, ALL);
    expect(items[0]?.hint).toBe(true);
    expect(items[2]?.author).toBe("Worker IncidentRadar");
    expect(items[3]?.author).toBe("Sara");
  });

  it("filters by kind", () => {
    expect(buildTimeline(timeline, { event: false, deployment: false, log: true })).toHaveLength(1);
  });
});
