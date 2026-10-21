import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { api } from "../api/client";
import type { Overview, TopologyEdge } from "../api/types";
import ServiceMap, { type MapService } from "../components/ServiceMap";
import { Skeleton } from "../components/Feedback";
import { EmptyState } from "../components/EmptyState";
import { t } from "../i18n";
import { formatCount, formatMs, formatPercent } from "../lib/format";
import { healthOf } from "../lib/health";
import { PERIODS, periodLabel, rangeOf, type PeriodId } from "../lib/period";
import { isTroubled } from "../lib/topology";

const REFRESH_MS = 15_000;
const CURRENT_WINDOW_MS = 2 * 60_000;
const MAP_PERIODS = PERIODS.filter((p) => p.id === "15m" || p.id === "1h" || p.id === "6h");

export default function MapPage() {
  const [period, setPeriod] = useState<PeriodId>("15m");

  const overview = useQuery({
    queryKey: ["overview", period, ""],
    queryFn: () => api<Overview>("/api/metrics/overview", { query: rangeOf(period) }),
    refetchInterval: REFRESH_MS,
  });
  // The colours show the current state, over the same 2 minutes as the alert rules: a failure that
  // started a minute ago must not be diluted in the figures of the whole period.
  const now = useQuery({
    queryKey: ["overview-now"],
    queryFn: () =>
      api<Overview>("/api/metrics/overview", {
        query: { from: new Date(Date.now() - CURRENT_WINDOW_MS).toISOString(), to: new Date().toISOString() },
      }),
    refetchInterval: REFRESH_MS,
  });
  const topology = useQuery({
    queryKey: ["topology", period],
    queryFn: () => api<TopologyEdge[]>("/api/topology", { query: rangeOf(period) }),
    refetchInterval: REFRESH_MS,
  });

  const connected = new Set((topology.data ?? []).flatMap((e) => [e.callerId, e.calleeId]));
  // Services that sent nothing during the period are left out, unless a call links them to the others.
  const since = Date.parse(rangeOf(period).from);
  const heardFrom = (s: { lastHeartbeat: string | null }) => s.lastHeartbeat !== null && Date.parse(s.lastHeartbeat) >= since;
  const shown = (overview.data?.services ?? []).filter(
    (s) => s.active && (s.requestCount > 0 || heardFrom(s) || connected.has(s.serviceId)),
  );
  const current = new Map((now.data?.services ?? []).map((s) => [s.serviceId, s]));
  const health = new Map(shown.map((s) => [s.serviceId, healthOf(current.get(s.serviceId) ?? s)]));
  const services: MapService[] = shown.map((s) => ({
    id: s.serviceId,
    name: s.name,
    health: health.get(s.serviceId)!,
    detail:
      s.requestCount > 0
        ? t("map.figures", { requests: formatCount(s.requestCount), rate: formatPercent(s.errorRate), p95: formatMs(s.p95Ms) })
        : t("map.noRequests"),
    incident: s.openIncidents > 0 ? t("map.openIncidents", { count: s.openIncidents }) : undefined,
  }));
  const edges = (topology.data ?? []).filter((e) => health.has(e.callerId) && health.has(e.calleeId));

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.map")}</h1>
          <div className="meta">{t("map.subtitle")}</div>
        </div>
        <div className="segmented" role="group" aria-label={t("common.period")}>
          {MAP_PERIODS.map((p) => (
            <button key={p.id} aria-pressed={p.id === period} onClick={() => setPeriod(p.id)}>
              {periodLabel(p.id)}
            </button>
          ))}
        </div>
      </div>

      {(overview.isError || topology.isError) && (
        <div className="error-box">{t("map.loadError", { error: (overview.error ?? topology.error)?.message ?? "" })}</div>
      )}
      {overview.isPending && (
        <div className="card">
          <Skeleton height={460} />
        </div>
      )}
      {overview.isSuccess && services.length === 0 && (
        <div className="card">
          <EmptyState kind="map" title={t("map.empty")} text={t("map.emptyText")} />
        </div>
      )}
      {services.length > 0 && (
        <div className="card">
          <ServiceMap
            services={services}
            edges={edges}
            failing={(e) => isTroubled(health.get(e.calleeId)!) && isTroubled(health.get(e.callerId)!)}
            height={460}
          />
        </div>
      )}
      <p className="meta">{t("map.legend")}</p>
    </>
  );
}
