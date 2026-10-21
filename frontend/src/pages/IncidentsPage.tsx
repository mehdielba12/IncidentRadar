import { useQuery } from "@tanstack/react-query";
import { useNavigate, useSearchParams } from "react-router";
import { api } from "../api/client";
import type { Incident, IncidentGroup, Service } from "../api/types";
import { useState } from "react";
import { EmptyState } from "../components/EmptyState";
import IncidentStats from "../components/IncidentStats";
import { SkeletonCards } from "../components/Feedback";
import { downloadFile, toCsv } from "../lib/export";
import { t } from "../i18n";
import { pollInterval } from "../lib/live";
import { formatAgo } from "../lib/format";
import { useNow } from "../lib/hooks";
import { describeTrigger, incidentTitle, isOpen, ruleName, severityLabel, statusLabel } from "../lib/incident";

const FILTERS = [
  { id: "true", label: "incidents.filter.open" },
  { id: "false", label: "incidents.filter.resolved" },
  { id: "", label: "incidents.filter.all" },
] as const;

const SORTS = ["priority", "recent", "oldest", "detections"] as const;
type Sort = (typeof SORTS)[number];

/** The API's order is priority: open first, critical first, most recent first. */
function sortIncidents(incidents: Incident[], sort: Sort): Incident[] {
  const list = [...incidents];
  if (sort === "recent") list.sort((a, b) => Date.parse(b.firstDetectedAt) - Date.parse(a.firstDetectedAt));
  if (sort === "oldest") list.sort((a, b) => Date.parse(a.firstDetectedAt) - Date.parse(b.firstDetectedAt));
  if (sort === "detections") list.sort((a, b) => b.detectionCount - a.detectionCount);
  return list;
}

function exportIncidents(incidents: Incident[]) {
  const csv = toCsv(
    ["#", t("common.service"), t("incidents.title"), t("rules.severity"), t("incidents.status"), t("incidents.firstDetected"), t("incidents.resolvedAt"), t("incidents.detections")],
    incidents.map((i) => [
      i.id,
      i.serviceName,
      incidentTitle(i),
      severityLabel(i.severity),
      statusLabel(i.status),
      i.firstDetectedAt,
      i.resolvedAt,
      i.detectionCount,
    ]),
  );
  downloadFile(`incidents-${new Date().toISOString().slice(0, 10)}.csv`, csv);
}

export default function IncidentsPage() {
  const [params, setParams] = useSearchParams();
  const open = params.get("open") ?? "true";
  const serviceId = params.get("serviceId") ?? "";
  const navigate = useNavigate();
  const [sort, setSort] = useState<Sort>("priority");

  function update(changes: Record<string, string>) {
    const next = new URLSearchParams(params);
    for (const [key, value] of Object.entries(changes)) {
      if (value === "" && key !== "open") next.delete(key);
      else next.set(key, value);
    }
    setParams(next);
  }

  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const groups = useQuery({
    queryKey: ["incident-groups"],
    queryFn: () => api<IncidentGroup[]>("/api/incidents/groups"),
    refetchInterval: () => pollInterval(),
    enabled: open === "true",
  });
  const incidents = useQuery({
    queryKey: ["incidents", open, serviceId],
    queryFn: () => api<Incident[]>("/api/incidents", { query: { open: open || undefined, serviceId } }),
    refetchInterval: () => pollInterval(),
  });

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.incidents")}</h1>
          <div className="meta">{t("incidents.subtitle")}</div>
        </div>
        <div className="toolbar">
          <label>
            {t("common.service")}
            <select value={serviceId} onChange={(e) => update({ serviceId: e.target.value })}>
              <option value="">{t("common.all")}</option>
              {services.data?.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t("incidents.sort")}
            <select value={sort} onChange={(e) => setSort(e.target.value as Sort)}>
              {SORTS.map((s) => (
                <option key={s} value={s}>
                  {t(`incidents.sort.${s}` as const)}
                </option>
              ))}
            </select>
          </label>
          <div className="segmented" role="group" aria-label={t("incidents.status")}>
            {FILTERS.map((f) => (
              <button key={f.id} aria-pressed={f.id === open} onClick={() => update({ open: f.id })}>
                {t(f.label)}
              </button>
            ))}
          </div>
        </div>
      </div>

      <IncidentStats onService={(id) => update({ serviceId: String(id), open: "" })} />

      {incidents.isError && <div className="error-box">{incidents.error.message}</div>}
      {incidents.isPending && <SkeletonCards count={3} height={130} />}

      <div className="grid" style={{ gap: 10 }}>
        {incidents.isSuccess && incidents.data.length === 0 && (
          <div className="card">
            {open === "true" ? (
              <EmptyState kind="quiet" title={t("incidents.noneOpen")} text={t("incidents.noneOpenText")} />
            ) : (
              <EmptyState kind="search" title={t("incidents.none")} />
            )}
          </div>
        )}
        {incidents.isSuccess && incidents.data.length > 0 && (
          <div className="row list-actions">
            <span className="meta">{t("incidents.count", { count: incidents.data.length })}</span>
            <span className="spacer" />
            <button className="link" onClick={() => exportIncidents(sortIncidents(incidents.data, sort))}>
              {t("logs.export")}
            </button>
          </div>
        )}
        {arrange(sortIncidents(incidents.data ?? [], sort), open === "true" ? (groups.data ?? []) : []).map((entry) =>
          entry.kind === "single" ? (
            <IncidentCard
              key={entry.incident.id}
              incident={entry.incident}
              onSelect={() => navigate(`/incidents/${entry.incident.id}`)}
            />
          ) : (
            <div key={`g${entry.members[0]!.id}`} className="incident-group">
              <div className="meta group-title">
                {t("incidents.linked", { count: entry.members.length })}
                {entry.origin ? t("incidents.origin", { service: entry.origin.serviceName, id: entry.origin.id }) : ""}
              </div>
              {entry.members.map((incident) => (
                <IncidentCard
                  key={incident.id}
                  incident={incident}
                  consequenceOf={entry.origin && entry.origin.id !== incident.id ? entry.origin : undefined}
                  onSelect={() => navigate(`/incidents/${incident.id}`)}
                />
              ))}
            </div>
          ),
        )}
      </div>
    </>
  );
}

type Entry =
  | { kind: "single"; incident: Incident }
  | { kind: "group"; members: Incident[]; origin: Incident | undefined };

/** Keeps the list order, but shows related incidents together, the probable origin first. */
function arrange(incidents: Incident[], groups: IncidentGroup[]): Entry[] {
  const byId = new Map(incidents.map((i) => [i.id, i]));
  const groupOf = new Map<number, IncidentGroup>();
  groups.forEach((g) => g.incidentIds.forEach((id) => groupOf.set(id, g)));
  const done = new Set<number>();
  const entries: Entry[] = [];
  for (const incident of incidents) {
    if (done.has(incident.id)) continue;
    const group = groupOf.get(incident.id);
    const members = group?.incidentIds.map((id) => byId.get(id)).filter((i): i is Incident => !!i) ?? [];
    if (!group || members.length < 2) {
      entries.push({ kind: "single", incident });
      done.add(incident.id);
      continue;
    }
    const origin = members.find((m) => m.id === group.originId);
    members.sort((a, b) => (a.id === group.originId ? -1 : b.id === group.originId ? 1 : a.id - b.id));
    members.forEach((m) => done.add(m.id));
    entries.push({ kind: "group", members, origin });
  }
  return entries;
}

function IncidentCard({
  incident,
  onSelect,
  consequenceOf,
}: {
  incident: Incident;
  onSelect: () => void;
  consequenceOf?: Incident;
}) {
  const now = useNow();
  return (
    <button className={`card service-card incident-card sev-edge-${incident.severity}`} onClick={onSelect}>
      <div className="head">
        <div>
          <div className="name">{incidentTitle(incident)}</div>
          <div className="meta">
            #{incident.id} · {incident.serviceName} · {t("incidents.rule", { rule: ruleName(incident.ruleType) })}
          </div>
        </div>
        <div className="row" style={{ justifyContent: "flex-end" }}>
          <span className={`badge sev-${incident.severity}`}>{severityLabel(incident.severity)}</span>
          <span className={`badge status-${incident.status}`}>{statusLabel(incident.status)}</span>
        </div>
      </div>
      <div>{describeTrigger(incident.ruleType, incident.triggerValues)}</div>
      {consequenceOf && (
        <div className="meta">{t("incidents.consequence", { id: consequenceOf.id, service: consequenceOf.serviceName })}</div>
      )}
      <div className="row meta">
        <span>{t("incidents.opened", { ago: formatAgo(incident.firstDetectedAt, now) })}</span>
        <span>·</span>
        <span>
          {t("incidents.lastDetection", {
            ago: formatAgo(incident.lastDetectedAt, now),
            count: incident.detectionCount,
          })}
        </span>
        {incident.assigneeName && (
          <>
            <span>·</span>
            <span>{t("incidents.assignee", { name: incident.assigneeName })}</span>
          </>
        )}
        {isOpen(incident) && (
          <span className={`badge ${incident.conditionActive ? "silent pulse" : "ok"}`}>
            {incident.conditionActive ? t("incidents.ongoing") : t("incidents.cleared")}
          </span>
        )}
      </div>
    </button>
  );
}
