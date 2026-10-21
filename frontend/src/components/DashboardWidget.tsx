import { useQuery } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { Link } from "react-router";
import { ApiError, api } from "../api/client";
import type {
  DashboardWidget as Widget,
  Deployment,
  Incident,
  MetricSeries,
  ServiceMetric,
  SloStatus,
  TimeSeries,
  UptimeCheck,
} from "../api/types";
import { t } from "../i18n";
import { formatMetric } from "../lib/business";
import { formatAgo, formatCount, formatMs, formatPercent } from "../lib/format";
import { ERROR_RATE_THRESHOLD, P95_THRESHOLD_MS } from "../lib/health";
import { incidentTitle, severityLabel } from "../lib/incident";
import { rangeOf, type PeriodId } from "../lib/period";
import { budgetLevel, describeBudget } from "../lib/slo";
import { UPTIME_TONE } from "../lib/uptime";
import { renderMarkdown } from "../lib/markdown";
import BusinessChart from "./BusinessChart";
import { EmptyState } from "./EmptyState";
import MetricChart from "./MetricChart";

const REFRESH_MS = 30_000;

/** One widget of a custom dashboard, reading its data from the endpoint of what it shows. */
export default function DashboardWidget({ widget, title, period }: { widget: Widget; title: string; period: PeriodId }) {
  switch (widget.type) {
    case "SERVICE_CHART":
      return <ServiceChart serviceId={widget.serviceId!} metric={widget.metric as ServiceMetric} title={title} period={period} />;
    case "BUSINESS_METRIC":
      return <BusinessMetric serviceId={widget.serviceId!} name={widget.metric ?? ""} title={title} period={period} />;
    case "INCIDENTS":
      return <OpenIncidents serviceId={widget.serviceId} title={title} />;
    case "UPTIME":
      return <Uptime serviceId={widget.serviceId} title={title} />;
    case "SLO":
      return <Objective serviceId={widget.serviceId!} title={title} />;
    case "NOTE":
      return (
        <WidgetCard title={title}>
          <div className="widget-note">{renderMarkdown(widget.text ?? "")}</div>
        </WidgetCard>
      );
  }
}

function WidgetCard({ title, link, children }: { title: string; link?: string; children: ReactNode }) {
  return (
    <div className="card widget-card">
      {title && (
        <div className="chart-title">
          <h2 style={{ margin: 0 }}>{title}</h2>
          {link && (
            <Link className="meta" to={link}>
              {t("boards.open")}
            </Link>
          )}
        </div>
      )}
      {children}
    </div>
  );
}

const CHARTS: Record<ServiceMetric, { kind: "bar" | "line"; color: string; format: (v: number | null) => string }> = {
  requests: { kind: "bar", color: "var(--chart-1)", format: (v) => (v === null ? "—" : formatCount(v)) },
  errorRate: { kind: "line", color: "var(--chart-2)", format: formatPercent },
  p95: { kind: "line", color: "var(--chart-3)", format: formatMs },
};

function ServiceChart({
  serviceId,
  metric,
  title,
  period,
}: {
  serviceId: number;
  metric: ServiceMetric;
  title: string;
  period: PeriodId;
}) {
  const series = useQuery({
    queryKey: ["timeseries", serviceId, period, null],
    queryFn: () => api<TimeSeries>("/api/metrics/timeseries", { query: { serviceId, ...rangeOf(period) } }),
    refetchInterval: REFRESH_MS,
  });
  const deployments = useQuery({
    queryKey: ["deployments", serviceId, period, null],
    queryFn: () => api<Deployment[]>("/api/deployments", { query: { serviceId, ...rangeOf(period) } }),
    refetchInterval: REFRESH_MS,
  });
  if (series.isError) return <WidgetError title={title} error={series.error} />;
  const chart = CHARTS[metric];
  const points = (series.data?.buckets ?? []).map((b) => ({
    t: Date.parse(b.time),
    requests: b.requests,
    errorRate: b.errorRate,
    p95: b.p95Ms,
  }));
  const threshold =
    metric === "errorRate"
      ? { value: ERROR_RATE_THRESHOLD, label: t("chart.threshold5") }
      : metric === "p95"
        ? { value: P95_THRESHOLD_MS, label: t("chart.threshold1s") }
        : undefined;
  return (
    <MetricChart
      title={title}
      subtitle={series.data ? t("dashboard.bucket", { n: Math.round(series.data.bucketSeconds / 60) }) : undefined}
      data={points}
      dataKey={metric}
      kind={chart.kind}
      color={chart.color}
      format={chart.format}
      deployments={deployments.data ?? []}
      threshold={threshold}
      zeroIsData={metric === "errorRate"}
    />
  );
}

function BusinessMetric({ serviceId, name, title, period }: { serviceId: number; name: string; title: string; period: PeriodId }) {
  const hours = period === "7d" ? 168 : 24;
  const series = useQuery({
    queryKey: ["business-metric", serviceId, name, hours],
    queryFn: () => api<MetricSeries>(`/api/business-metrics/${serviceId}/${encodeURIComponent(name)}`, { query: { hours } }),
    refetchInterval: 60_000,
  });
  if (series.isError) return <WidgetError title={title} error={series.error} />;
  const m = series.data?.metric;
  return (
    <WidgetCard title={title} link={`/business/${serviceId}/${encodeURIComponent(name)}`}>
      {m && (
        <div className="meta">
          {t("business.lastHour")} : <strong>{formatMetric(m.lastHour, m.unit)}</strong> ·{" "}
          {t("business.sameHourBefore", { value: formatMetric(m.sameHourBefore, m.unit) })}
        </div>
      )}
      {series.data ? <BusinessChart series={series.data} height={200} /> : <div className="skeleton" style={{ height: 200 }} />}
    </WidgetCard>
  );
}

function OpenIncidents({ serviceId, title }: { serviceId: number | null; title: string }) {
  const incidents = useQuery({
    queryKey: ["incidents", { open: true, serviceId }],
    queryFn: () => api<Incident[]>("/api/incidents", { query: { open: "true", serviceId: serviceId ?? undefined } }),
    refetchInterval: REFRESH_MS,
  });
  if (incidents.isError) return <WidgetError title={title} error={incidents.error} />;
  const list = incidents.data ?? [];
  return (
    <WidgetCard title={title} link="/incidents">
      {incidents.isSuccess && list.length === 0 && <EmptyState kind="quiet" title={t("boards.noIncident")} compact />}
      <ul className="widget-list">
        {list.slice(0, 6).map((i) => (
          <li key={i.id}>
            <span className={`badge sev-${i.severity}`}>{severityLabel(i.severity)}</span>
            <Link to={`/incidents/${i.id}`} className="widget-list-main" title={incidentTitle(i)}>
              {incidentTitle(i)}
            </Link>
            <span className="meta">{formatAgo(i.firstDetectedAt)}</span>
          </li>
        ))}
      </ul>
      {list.length > 6 && <div className="meta">{t("boards.more", { count: list.length - 6 })}</div>}
    </WidgetCard>
  );
}

function Uptime({ serviceId, title }: { serviceId: number | null; title: string }) {
  const checks = useQuery({ queryKey: ["uptime"], queryFn: () => api<UptimeCheck[]>("/api/uptime"), refetchInterval: 15_000 });
  if (checks.isError) return <WidgetError title={title} error={checks.error} />;
  const list = (checks.data ?? []).filter((c) => serviceId === null || c.serviceId === serviceId);
  return (
    <WidgetCard title={title} link="/uptime">
      {checks.isSuccess && list.length === 0 && <EmptyState kind="target" title={t("uptime.none")} compact />}
      <ul className="widget-list">
        {list.map((c) => (
          <li key={c.id}>
            <span className={`badge ${UPTIME_TONE[c.state]}`}>{t(`uptime.state.${c.state}` as const)}</span>
            <Link to={`/uptime/${c.id}`} className="widget-list-main">
              {c.name}
            </Link>
            <span className="meta" title={t("uptime.availability24h")}>
              {formatPercent(c.availability24h)}
            </span>
          </li>
        ))}
      </ul>
    </WidgetCard>
  );
}

function Objective({ serviceId, title }: { serviceId: number; title: string }) {
  const slos = useQuery({ queryKey: ["slos"], queryFn: () => api<SloStatus[]>("/api/slos"), refetchInterval: 60_000 });
  if (slos.isError) return <WidgetError title={title} error={slos.error} />;
  const slo = slos.data?.find((s) => s.serviceId === serviceId);
  if (slos.isSuccess && (!slo || slo.objective === null)) {
    return (
      <WidgetCard title={title} link="/slo">
        <EmptyState kind="target" title={t("boards.noObjective")} compact />
      </WidgetCard>
    );
  }
  const level = budgetLevel(slo?.budgetRemaining ?? null);
  const width = Math.max(0, Math.min(1, slo?.budgetRemaining ?? 0)) * 100;
  return (
    <WidgetCard title={title} link="/slo">
      {slo && (
        <>
          <div className="slo-availability">
            <span className="slo-value">{formatPercent(slo.availability)}</span>
            <span className="meta">{t("slo.availability")}</span>
          </div>
          <div className="slo-budget-label row" style={{ justifyContent: "space-between" }}>
            <span>{t("slo.budgetRemaining")}</span>
            <span className={`badge ${level}`}>{formatPercent(slo.budgetRemaining)}</span>
          </div>
          <div className={`slo-bar ${level}`} aria-hidden="true">
            <div style={{ width: `${width}%` }} />
          </div>
          <div className="meta">{describeBudget(slo)}</div>
        </>
      )}
    </WidgetCard>
  );
}

function WidgetError({ title, error }: { title: string; error: Error }) {
  const gone = error instanceof ApiError && (error.status === 404 || error.status === 400);
  return (
    <WidgetCard title={title}>
      <div className="error-box">{gone ? t("boards.gone") : error.message}</div>
    </WidgetCard>
  );
}
