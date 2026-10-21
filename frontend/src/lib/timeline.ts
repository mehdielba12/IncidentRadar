import type { Timeline } from "../api/types";
import { t, type MessageKey } from "../i18n";
import { statusLabel } from "./incident";

export type TimelineItemKind = "event" | "deployment" | "log";

export interface TimelineItem {
  kind: TimelineItemKind;
  key: string;
  /** Evidence id used by the AI analysis (E5, D3, L12). */
  evidenceId: string;
  at: string;
  title: string;
  detail?: string;
  author?: string;
  level?: string;
  requestId?: string | null;
  /** deployment shortly before the first detection */
  hint?: boolean;
}

export function eventTitle(type: string, payload: Record<string, unknown>): { title: string; detail?: string } {
  switch (type) {
    case "DETECTED":
      return { title: t("event.DETECTED") };
    case "CONDITION_CLEARED":
      return { title: t("event.CONDITION_CLEARED"), detail: t("event.CONDITION_CLEARED.detail") };
    case "CONDITION_RETURNED":
      return { title: t("event.CONDITION_RETURNED") };
    case "ASSIGNED":
      return { title: t("event.ASSIGNED", { name: String(payload.assigneeName ?? "?") }) };
    case "STATUS_CHANGED":
      return payload.via === "slack"
        ? {
            title: t("event.STATUS_CHANGED", { from: status(payload.from), to: status(payload.to) }),
            detail: t("event.viaSlack", { user: String(payload.slackUser ?? "?") }),
          }
        : { title: t("event.STATUS_CHANGED", { from: status(payload.from), to: status(payload.to) }) };
    case "PAGED":
      return { title: t("event.PAGED", { names: names(payload.names) }) };
    case "ESCALATED":
      return { title: t("event.ESCALATED", { level: Number(payload.level ?? 0), names: names(payload.names) }) };
    case "ROLE_ASSIGNED":
      return {
        title: payload.name
          ? t("event.ROLE_ASSIGNED", { role: t(payload.role === "COMMS" ? "warroom.role.comms" : "warroom.role.commander"), name: String(payload.name) })
          : t("event.ROLE_CLEARED", { role: t(payload.role === "COMMS" ? "warroom.role.comms" : "warroom.role.commander") }),
      };
    case "PUBLIC_UPDATE":
      return {
        title: t("event.PUBLIC_UPDATE", { status: t(`status.update.${String(payload.status)}` as MessageKey) }),
        detail: String(payload.message ?? ""),
      };
    case "RUNBOOK_STEP":
      return {
        title: t(payload.done ? "event.RUNBOOK_DONE" : "event.RUNBOOK_UNDONE", { n: Number(payload.step ?? 0) + 1 }),
        detail: String(payload.text ?? ""),
      };
    case "COMMENTED":
      return { title: t("event.COMMENTED"), detail: String(payload.text ?? "") };
    case "AI_ANALYSIS":
      return { title: t("event.AI_ANALYSIS", { model: String(payload.model ?? t("event.unknownModel")) }) };
    default:
      return { title: type };
  }
}

function names(value: unknown): string {
  return Array.isArray(value) ? value.map(String).join(", ") : String(value ?? "?");
}

function status(value: unknown): string {
  const s = String(value);
  return s === "OPEN" || s === "IN_PROGRESS" || s === "RESOLVED" ? statusLabel(s) : s;
}

/** Merges history, deployments and error logs into one chronological list (oldest first). */
export function buildTimeline(timeline: Timeline, include: Record<TimelineItemKind, boolean>): TimelineItem[] {
  const items: TimelineItem[] = [];
  if (include.event) {
    for (const e of timeline.detail.events) {
      items.push({
        kind: "event",
        key: `e${e.id}`,
        evidenceId: `E${e.id}`,
        at: e.createdAt,
        ...eventTitle(e.type, e.payload),
        author: e.authorName ?? (e.payload.via === "slack" ? t("event.slack") : t("event.worker")),
      });
    }
  }
  if (include.deployment) {
    for (const d of timeline.deployments) {
      items.push({
        kind: "deployment",
        key: `d${d.deployment.id}`,
        evidenceId: `D${d.deployment.id}`,
        at: d.deployment.timestamp,
        title: t("event.deployment", { version: d.deployment.version }),
        detail: d.deployment.description || undefined,
        hint: d.minutesBeforeDetection !== null,
      });
    }
  }
  if (include.log) {
    for (const l of timeline.logs) {
      items.push({
        kind: "log",
        key: `l${l.id}`,
        evidenceId: `L${l.id}`,
        at: l.timestamp,
        title: l.message,
        level: l.level,
        requestId: l.requestId,
      });
    }
  }
  return items.sort((a, b) => Date.parse(a.at) - Date.parse(b.at) || a.key.localeCompare(b.key));
}
