import type { AnalysisRecord, Impact, RelatedIncident, Timeline } from "../api/types";
import { formatCount, formatDateTime, formatDuration, formatMs, formatPercent } from "./format";
import { getLang, t } from "../i18n";
import { describeTrigger, statusLabel } from "./incident";
import { eventTitle } from "./timeline";

/**
 * A post-mortem drafted from the incident's data only: what happened, what it cost, when, the leads
 * on its cause (each labelled with its source), and how it was resolved. The team completes the
 * root cause and the follow-up actions; nothing here is presented as more certain than the data.
 */
export interface Postmortem {
  title: string;
  status: string;
  summary: string;
  keyFigures: { label: string; value: string }[];
  impact: { service: string; role: string; requests: string; failed: string; errorRate: string; worstP95: string }[];
  timeline: { at: string; text: string }[];
  leads: { source: string; text: string }[];
  resolution: string;
  followUps: string[];
}

export interface PostmortemInput {
  timeline: Timeline;
  impact: Impact;
  related: RelatedIncident[];
}

const between = (from: string, to: string) => (Date.parse(to) - Date.parse(from)) / 1000;

export function buildPostmortem({ timeline, impact, related }: PostmortemInput): Postmortem {
  const { incident, events } = timeline.detail;
  const own = impact.services.find((s) => s.incidentService);
  const origin = related.find((r) => r.probableOrigin);
  const consequences = related.filter((r) => r.probableConsequence);
  const hints = timeline.deployments.filter((d) => d.minutesBeforeDetection !== null);
  const analyses = events.filter((e) => e.type === "AI_ANALYSIS");
  const analysis = (analyses[analyses.length - 1]?.payload as unknown as AnalysisRecord | undefined) ?? null;

  const taken = events.find((e) => e.type === "ASSIGNED" || (e.type === "STATUS_CHANGED" && e.payload.to === "IN_PROGRESS"));
  const resolved = [...events].reverse().find((e) => e.type === "STATUS_CHANGED" && e.payload.to === "RESOLVED");
  // The resolution note is the comment saved in the same transaction as the status change: the event
  // just before it, by the same author, at the same moment.
  const before = resolved ? events[events.indexOf(resolved) - 1] : undefined;
  const note =
    before &&
    resolved &&
    before.type === "COMMENTED" &&
    before.authorId === resolved.authorId &&
    Math.abs(between(before.createdAt, resolved.createdAt)) < 5
      ? before
      : undefined;

  const failed = own
    ? t("pm.failed", { failed: formatCount(own.failedRequests), requests: formatCount(own.requests) })
    : null;
  const title = incidentTitleOf(incident);
  const duration = t(impact.ongoing ? "pm.durationSoFar" : "pm.duration", {
    duration: formatDuration(impact.durationSeconds),
  });
  const summary = [
    `${title}${sep()}${describeTrigger(incident.ruleType, incident.triggerValues)}.`,
    `${duration}${failed ? `, ${failed}` : ""}.`,
    origin ? t("pm.originProbable", { id: origin.id, service: origin.serviceName }) : null,
    consequences.length > 0
      ? t("pm.causeOf", { list: consequences.map((c) => `#${c.id} (${c.serviceName})`).join(", ") })
      : null,
  ]
    .filter(Boolean)
    .join(" ");

  const keyFigures = [
    { label: t("pm.fig.start"), value: formatDateTime(impact.start) },
    { label: t("pm.fig.detection"), value: formatDateTime(incident.firstDetectedAt) },
    {
      label: t("pm.fig.taken"),
      value: taken
        ? t("pm.afterDetection", { duration: formatDuration(between(incident.firstDetectedAt, taken.createdAt)) })
        : "—",
    },
    {
      label: t("pm.fig.resolution"),
      value: resolved
        ? t("pm.afterDetection", { duration: formatDuration(between(incident.firstDetectedAt, resolved.createdAt)) })
        : t("pm.notResolved"),
    },
    {
      label: t("pm.fig.total"),
      value: formatDuration(impact.durationSeconds) + (impact.ongoing ? t("pm.ongoing") : ""),
    },
  ];

  const impactRows = impact.services.map((s) => ({
    service: s.serviceName,
    role: s.incidentService ? t("pm.role.own") : t("pm.role.related"),
    requests: formatCount(s.requests),
    failed: formatCount(s.failedRequests),
    errorRate: formatPercent(s.errorRate),
    worstP95: formatMs(s.worstMinuteP95Ms),
  }));

  const entries = [
    ...timeline.deployments
      .filter((d) => Date.parse(d.deployment.timestamp) >= Date.parse(impact.start) - 30 * 60_000)
      .map((d) => ({ at: d.deployment.timestamp, text: t("event.deployment", { version: d.deployment.version }) })),
    ...related.map((r) => ({
      at: r.firstDetectedAt,
      text:
        t("pm.relatedOpened", { id: r.id, service: r.serviceName }) + (r.probableOrigin ? t("pm.relatedOrigin") : ""),
    })),
    ...events
      .filter((e) => e.type !== "AI_ANALYSIS")
      .map((e) => {
        const { title, detail } = eventTitle(e.type, e.payload);
        const who = e.authorName ? ` (${e.authorName})` : "";
        const comment = detail && e.type === "COMMENTED" ? `${sep()}${quote(detail)}` : "";
        return { at: e.createdAt, text: `${title}${comment}${who}` };
      }),
  ].sort((a, b) => Date.parse(a.at) - Date.parse(b.at));

  const leads: Postmortem["leads"] = [];
  if (origin) {
    leads.push({
      source: t("pm.lead.correlation"),
      text: t("pm.lead.correlationText", {
        count: origin.sharedRequests,
        origin: origin.serviceName,
        service: incident.serviceName,
        id: origin.id,
      }),
    });
  }
  for (const h of hints) {
    leads.push({
      source: t("pm.lead.time"),
      text: t("pm.lead.timeText", { version: h.deployment.version, minutes: h.minutesBeforeDetection ?? 0 }),
    });
  }
  if (analysis) {
    leads.push({ source: t("pm.lead.ai", { model: analysis.model }), text: analysis.analysis.summary });
    for (const h of analysis.analysis.hypotheses.slice(0, 3)) {
      leads.push({
        source: t("pm.lead.hypothesis", { rank: h.rank }),
        text: t("pm.lead.hypothesisText", { statement: h.statement, checks: h.checks.join(" ; ") }),
      });
    }
  }
  if (leads.length === 0) leads.push({ source: t("pm.lead.data"), text: t("pm.lead.none") });

  const by = resolved?.authorName ? t("pm.by", { name: resolved.authorName }) : "";
  const ending = note
    ? `${sep()}${quote(String(note.payload.text ?? ""))}`
    : resolved?.authorName
      ? "."
      : t("pm.automatically");
  const resolution = resolved
    ? `${t("pm.resolvedOn", { date: formatDateTime(resolved.createdAt) })}${by}${ending}`
    : t("pm.notYetResolved");

  const followUps = [
    ...(origin
      ? [t("pm.follow.resilience", { service: incident.serviceName, origin: origin.serviceName })]
      : []),
    ...hints.map((h) => t("pm.follow.review", { version: h.deployment.version })),
    t("pm.follow.root"),
  ];

  return {
    title: t("pm.title", { id: incident.id, title }),
    status: statusLabel(incident.status),
    summary,
    keyFigures,
    impact: impactRows,
    timeline: entries.map((e) => ({ at: formatDateTime(e.at), text: e.text })),
    leads,
    resolution,
    followUps,
  };
}

/** French puts a space before a colon and uses guillemets. */
const sep = () => (getLang() === "fr" ? " : " : ": ");
const quote = (text: string) => (getLang() === "fr" ? `« ${text} »` : `“${text}”`);
const incidentTitleOf = (i: Timeline["detail"]["incident"]) =>
  t(`ruleTitle.${i.ruleType}` as const, { service: i.serviceName });
const HEADERS = () => [
  t("common.service"),
  t("pm.col.role"),
  t("pm.col.requests"),
  t("pm.col.failed"),
  t("pm.col.errorRate"),
  t("pm.col.p95"),
];

const cell = (s: string) => s.replaceAll("|", "\\|").replaceAll("\n", " ");

export function toMarkdown(pm: Postmortem): string {
  return [
    `# ${pm.title}`,
    "",
    t("pm.status", { status: pm.status }),
    "",
    `## ${t("pm.summary")}`,
    "",
    pm.summary,
    "",
    `## ${t("pm.keyFigures")}`,
    "",
    ...pm.keyFigures.map((f) => `- **${f.label}**${sep()}${f.value}`),
    "",
    `## ${t("pm.impact")}`,
    "",
    `| ${HEADERS().join(" | ")} |`,
    "|---|---|---|---|---|---|",
    ...pm.impact.map((r) => `| ${[r.service, r.role, r.requests, r.failed, r.errorRate, r.worstP95].map(cell).join(" | ")} |`),
    "",
    `## ${t("pm.chronology")}`,
    "",
    ...pm.timeline.map((t) => `- ${t.at} — ${t.text}`),
    "",
    `## ${t("pm.leads")}`,
    "",
    ...pm.leads.map((l) => `- **${l.source}**${sep()}${l.text}`),
    "",
    `## ${t("pm.resolution")}`,
    "",
    pm.resolution,
    "",
    `## ${t("pm.followUps")}`,
    "",
    ...pm.followUps.map((f) => `- [ ] ${f}`),
    "",
    t("pm.md.footer"),
    "",
  ].join("\n");
}
