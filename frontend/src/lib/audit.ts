import type { AuditEntry } from "../api/types";
import { t, type MessageKey } from "../i18n";

/** What each change means, by method and route template; anything else is shown as its route. */
const ACTIONS: Record<string, MessageKey> = {
  "PUT /api/rules/{id}": "audit.a.ruleUpdate",
  "POST /api/rules/custom": "audit.a.customCreate",
  "PUT /api/rules/custom/{id}": "audit.a.customUpdate",
  "DELETE /api/rules/custom/{id}": "audit.a.customDelete",
  "POST /api/services": "audit.a.serviceCreate",
  "PATCH /api/services/{id}": "audit.a.serviceUpdate",
  "POST /api/services/{id}/keys": "audit.a.keyCreate",
  "POST /api/services/{id}/keys/{keyId}/revoke": "audit.a.keyRevoke",
  "POST /api/users": "audit.a.userCreate",
  "PATCH /api/users/{id}": "audit.a.userUpdate",
  "POST /api/invitations": "audit.a.inviteCreate",
  "DELETE /api/invitations/{id}": "audit.a.inviteRevoke",
  "PUT /api/organization": "audit.a.orgRename",
  "PUT /api/organization/sso-domain": "audit.a.orgSso",
  "PUT /api/organization/status-page": "audit.a.orgStatusPage",
  "PUT /api/organization/notifications": "audit.a.orgNotifications",
  "PUT /api/oncall": "audit.a.oncall",
  "POST /api/silences": "audit.a.silenceCreate",
  "DELETE /api/silences/{id}": "audit.a.silenceEnd",
  "PUT /api/slos/{serviceId}": "audit.a.sloSet",
  "DELETE /api/slos/{serviceId}": "audit.a.sloDelete",
  "POST /api/uptime": "audit.a.uptimeCreate",
  "PUT /api/uptime/{id}": "audit.a.uptimeUpdate",
  "DELETE /api/uptime/{id}": "audit.a.uptimeDelete",
  "POST /api/incidents/{id}/assign": "audit.a.incidentAssign",
  "POST /api/incidents/{id}/status": "audit.a.incidentStatus",
  "POST /api/incidents/{id}/comments": "audit.a.incidentComment",
  "POST /api/incidents/{id}/runbook": "audit.a.incidentRunbook",
  "POST /api/incidents/{id}/analysis": "audit.a.incidentAnalysis",
  "PUT /api/incidents/{id}/war-room/roles": "audit.a.warRoles",
  "POST /api/incidents/{id}/war-room/status-updates": "audit.a.warUpdate",
  "POST /api/errors/{id}/status": "audit.a.errorStatus",
  "POST /api/reports/{week}/send": "audit.a.reportSend",
  "PUT /api/reports/settings": "audit.a.reportSettings",
  "PUT /api/business-metrics/{serviceId}/{name}": "audit.a.metricDefine",
  "POST /api/api-keys": "audit.a.apiKeyCreate",
  "DELETE /api/api-keys/{id}": "audit.a.apiKeyRevoke",
  "POST /api/dashboards": "audit.a.boardCreate",
  "PUT /api/dashboards/{id}": "audit.a.boardUpdate",
  "DELETE /api/dashboards/{id}": "audit.a.boardDelete",
  "PATCH /api/auth/me": "audit.a.profile",
  "POST /api/auth/password": "audit.a.password",
};

export function auditAction(e: Pick<AuditEntry, "method" | "route">): string {
  const key = ACTIONS[`${e.method} ${e.route}`];
  return key ? t(key) : `${e.method} ${e.route}`;
}

/** Where the change applies, as a link in the interface when there is a page for it. */
export function auditTarget(e: Pick<AuditEntry, "route" | "pathVariables">): { label: string; to: string | null } | null {
  const v = e.pathVariables as Record<string, string>;
  if (e.route.startsWith("/api/incidents/") && v.id) return { label: `#${v.id}`, to: `/incidents/${v.id}` };
  if (e.route.startsWith("/api/errors/") && v.id) return { label: `#${v.id}`, to: `/errors/${v.id}` };
  if (e.route.startsWith("/api/uptime/") && v.id) return { label: `#${v.id}`, to: `/uptime/${v.id}` };
  if (e.route.startsWith("/api/business-metrics/") && v.name) {
    return { label: v.name, to: `/business/${v.serviceId}/${encodeURIComponent(v.name)}` };
  }
  if (e.route.startsWith("/api/reports/") && v.week) return { label: v.week, to: `/reports/${v.week}` };
  if (e.route.startsWith("/api/rules")) return { label: v.id ? `#${v.id}` : "", to: "/rules" };
  const id = v.id ?? v.serviceId;
  return id ? { label: `#${id}`, to: null } : null;
}

/** "rules", "services"… from "/api/rules/{id}". */
export function auditResource(route: string): string {
  return route.split("/")[2] ?? "";
}
