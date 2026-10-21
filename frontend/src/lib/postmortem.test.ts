import { describe, expect, it } from "vitest";
import type { Impact, RelatedIncident, Timeline } from "../api/types";
import { formatDuration } from "./format";
import { buildPostmortem, toMarkdown } from "./postmortem";

const incident: Timeline["detail"]["incident"] = {
  id: 79,
  title: "Taux d'erreurs 5xx élevé sur commandes",
  status: "RESOLVED",
  severity: "CRITICAL",
  serviceId: 2,
  serviceName: "commandes",
  ruleType: "HIGH_ERROR_RATE",
  ruleName: "Erreurs élevées",
  ruleId: 1,
  firstDetectedAt: "2026-10-10T10:05:00Z",
  lastDetectedAt: "2026-10-10T10:12:00Z",
  detectionCount: 12,
  conditionActive: false,
  triggerValues: { errorRate: 0.3, errors: 60, requests: 200, threshold: 0.05 },
  assigneeId: 7,
  assigneeName: "Sara",
  resolvedAt: "2026-10-10T10:25:00Z",
};

const event = (id: number, type: string, at: string, payload: Record<string, unknown> = {}, author = true) => ({
  id,
  type,
  authorId: author ? 7 : null,
  authorName: author ? "Sara" : null,
  payload,
  createdAt: at,
});

const timeline: Timeline = {
  detail: {
    incident,
    events: [
      event(1, "DETECTED", "2026-10-10T10:05:00Z", {}, false),
      event(2, "ASSIGNED", "2026-10-10T10:08:00Z", { assigneeName: "Sara" }),
      event(3, "COMMENTED", "2026-10-10T10:24:58Z", { text: "Hypothèse : le catalogue" }),
      event(5, "COMMENTED", "2026-10-10T10:25:00Z", { text: "Rollback du catalogue en 1.3.9" }),
      event(4, "STATUS_CHANGED", "2026-10-10T10:25:00.300Z", { from: "IN_PROGRESS", to: "RESOLVED" }),
    ],
  },
  from: "2026-10-10T09:35:00Z",
  to: "2026-10-10T10:40:00Z",
  metrics: { serviceId: 2, from: "", to: "", bucketSeconds: 60, buckets: [] },
  deployments: [
    {
      deployment: {
        id: 3,
        serviceId: 2,
        serviceName: "commandes",
        timestamp: "2026-10-10T10:01:00Z",
        version: "2.0.0",
        description: "",
      },
      minutesBeforeDetection: 4,
    },
  ],
  logs: [],
  logsTruncated: false,
};

const impact: Impact = {
  start: "2026-10-10T10:03:00Z",
  end: "2026-10-10T10:25:00Z",
  durationSeconds: 1320,
  ongoing: false,
  services: [
    {
      serviceId: 2,
      serviceName: "commandes",
      incidentService: true,
      requests: 2000,
      failedRequests: 412,
      errorRate: 0.206,
      worstMinuteP95Ms: 950,
    },
    {
      serviceId: 1,
      serviceName: "cata|logue",
      incidentService: false,
      requests: 2400,
      failedRequests: 430,
      errorRate: 0.179,
      worstMinuteP95Ms: 1200,
    },
  ],
};

const related: RelatedIncident[] = [
  {
    id: 78,
    title: "Taux d'erreurs 5xx élevé sur catalogue",
    ruleType: "HIGH_ERROR_RATE",
    status: "RESOLVED",
    serviceName: "catalogue",
    firstDetectedAt: "2026-10-10T10:04:50Z",
    sameService: false,
    sharedRequests: 28,
    probableOrigin: true,
    probableConsequence: false,
  },
];

describe("formatDuration", () => {
  it("reads naturally", () => {
    expect(formatDuration(45)).toBe("45 s");
    expect(formatDuration(1320)).toBe("22 min");
    expect(formatDuration(3900)).toBe("1 h 05 min");
    expect(formatDuration(5 * 86_400 - 60)).toBe("4 j 23 h");
  });
});

describe("buildPostmortem", () => {
  const pm = buildPostmortem({ timeline, impact, related });

  it("summarises the incident, its cost and its probable origin", () => {
    expect(pm.summary).toContain("Durée : 22 min, 412 requêtes en échec sur 2");
    expect(pm.summary).toContain("Origine probable : incident #78 sur catalogue.");
  });

  it("measures the time to take charge and to resolve", () => {
    const figures = Object.fromEntries(pm.keyFigures.map((f) => [f.label, f.value]));
    expect(figures["Prise en charge"]).toBe("3 min après la détection");
    expect(figures["Résolution"]).toBe("20 min après la détection");
  });

  it("labels every lead with its source, a deployment being only a time hint", () => {
    expect(pm.leads.map((l) => l.source)).toEqual(["Corrélation", "Indice temporel"]);
    expect(pm.leads[1]!.text).toContain("pas une preuve de cause");
  });

  it("quotes the resolution note and puts events in order", () => {
    expect(pm.resolution).toContain("par Sara : « Rollback du catalogue en 1.3.9 »");
    expect(pm.timeline[0]!.text).toBe("Déploiement de la version 2.0.0");
    expect(pm.timeline[1]!.text).toContain("Incident lié #78");
  });

  it("proposes follow-ups and leaves the root cause to the team", () => {
    expect(pm.followUps[0]).toContain("Rendre commandes plus résilient aux pannes de catalogue");
    expect(pm.followUps.at(-1)).toContain("à compléter");
  });

  it("exports valid Markdown tables", () => {
    const md = toMarkdown(pm);
    expect(md).toContain("# Post-mortem — incident #79");
    expect(md).toContain("| cata\\|logue | incident corrélé |");
    expect(md).toContain("- [ ] Cause racine");
  });
});
