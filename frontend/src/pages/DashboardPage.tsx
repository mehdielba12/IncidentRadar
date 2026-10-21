import { useQuery } from "@tanstack/react-query";
import { useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import { api } from "../api/client";
import type { Deployment, Environment, Overview, ServiceOverview, Sparkline as SparklineData, TimeSeries } from "../api/types";
import { SkeletonCards } from "../components/Feedback";
import { useOpenIncidents } from "../components/IncidentNotifier";
import MetricChart, { type Point } from "../components/MetricChart";
import Onboarding from "../components/Onboarding";
import Sparkline from "../components/Sparkline";
import { t } from "../i18n";
import { formatAgo, formatCount, formatMs, formatPercent, formatTime } from "../lib/format";
import { ERROR_RATE_THRESHOLD, P95_THRESHOLD_MS, healthLabel, healthOf } from "../lib/health";
import { useAnimatedNumber, useNow } from "../lib/hooks";
import { PERIODS, periodLabel, rangeOf, type PeriodId } from "../lib/period";
import { toast } from "../lib/toast";

const REFRESH_MS = 15_000;
/** While waiting for a new organization's first data. */
const ONBOARDING_REFRESH_MS = 3_000;
const ENVIRONMENTS: (Environment | "")[] = ["", "PRODUCTION", "STAGING", "DEVELOPMENT"];

const silentForever = (s: ServiceOverview) => s.requestCount === 0 && s.lastHeartbeat === null;

/** A period selected by dragging across a chart; replaces the period buttons until reset. */
type Zoom = { from: number; to: number } | null;

function rangeFor(period: PeriodId, zoom: Zoom) {
  return zoom ? { from: new Date(zoom.from).toISOString(), to: new Date(zoom.to).toISOString() } : rangeOf(period);
}

export default function DashboardPage() {
  const [period, setPeriod] = useState<PeriodId>("1h");
  const [environment, setEnvironment] = useState<Environment | "">("");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [zoom, setZoom] = useState<Zoom>(null);

  const overview = useQuery({
    queryKey: ["overview", period, environment, zoom],
    queryFn: () =>
      api<Overview>("/api/metrics/overview", {
        query: { ...rangeFor(period, zoom), environment: environment || undefined },
      }),
    refetchInterval: (query) =>
      zoom ? false : query.state.data?.services.every(silentForever) ? ONBOARDING_REFRESH_MS : REFRESH_MS,
  });
  const sparklines = useQuery({
    queryKey: ["sparklines", period, zoom],
    queryFn: () => api<SparklineData[]>("/api/metrics/sparklines", { query: rangeFor(period, zoom) }),
    refetchInterval: zoom ? false : REFRESH_MS,
  });
  const sparkOf = useMemo(() => new Map((sparklines.data ?? []).map((s) => [s.serviceId, s])), [sparklines.data]);

  const services = useMemo(() => overview.data?.services ?? [], [overview.data]);
  const fresh = overview.isSuccess && environment === "" && services.every(silentForever);
  // Deactivated services send nothing and are not watched: out of the way unless asked for, after the others.
  const [showInactive, setShowInactive] = useState(false);
  const active = services.filter((s) => s.active);
  const inactiveCount = services.length - active.length;
  const listed = showInactive ? [...active, ...services.filter((s) => !s.active)] : active;
  const selected = listed.find((s) => s.serviceId === selectedId) ?? listed[0];

  // The first data of a new organization: say so, the onboarding panel gives way to the dashboard.
  const wasFresh = useRef(false);
  useEffect(() => {
    if (fresh) wasFresh.current = true;
    else if (wasFresh.current && overview.isSuccess) {
      wasFresh.current = false;
      const first = services.find((s) => !silentForever(s));
      if (first) toast.success(t("onboarding.received", { service: first.name }));
    }
  }, [fresh, overview.isSuccess, services]);

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.dashboard")}</h1>
          <div className="meta">{t("dashboard.refresh")}</div>
        </div>
        {!fresh && (
          <div className="toolbar">
            <label>
              {t("common.environment")}
              <select value={environment} onChange={(e) => setEnvironment(e.target.value as Environment | "")}>
                {ENVIRONMENTS.map((env) => (
                  <option key={env} value={env}>
                    {env ? t(`env.${env}` as const) : t("common.all")}
                  </option>
                ))}
              </select>
            </label>
            {zoom ? (
              <div className="zoom-chip" role="status">
                {t("dashboard.zoomed", {
                  from: formatTime(new Date(zoom.from).toISOString()),
                  to: formatTime(new Date(zoom.to).toISOString()),
                })}
                <button className="link" onClick={() => setZoom(null)}>
                  {t("dashboard.resetZoom")}
                </button>
              </div>
            ) : (
              <div className="segmented" role="group" aria-label={t("common.period")}>
                {PERIODS.map((p) => (
                  <button key={p.id} aria-pressed={p.id === period} onClick={() => setPeriod(p.id)}>
                    {periodLabel(p.id)}
                  </button>
                ))}
              </div>
            )}
          </div>
        )}
      </div>

      {overview.isError && (
        <div className="error-box">{t("dashboard.loadError", { error: overview.error.message })}</div>
      )}
      {overview.isPending && <SkeletonCards count={3} />}
      {fresh && <Onboarding services={services} />}

      {!fresh && overview.isSuccess && (
        <>
          <Kpis services={active} />
          <div className="grid services-grid">
            {listed.map((s) => (
              <ServiceCard
                key={s.serviceId}
                service={s}
                selected={s.serviceId === selected?.serviceId}
                onSelect={() => setSelectedId(s.serviceId)}
                spark={sparkOf.get(s.serviceId)}
              />
            ))}
          </div>
          {inactiveCount > 0 && (
            <button className="link" style={{ marginTop: 10 }} onClick={() => setShowInactive((v) => !v)}>
              {showInactive ? t("dashboard.hideInactive") : t("dashboard.showInactive", { count: inactiveCount })}
            </button>
          )}
          {selected && (
            <ServiceCharts
              service={selected}
              period={period}
              zoom={zoom}
              onZoom={(from, to) => setZoom({ from, to })}
            />
          )}
        </>
      )}
    </>
  );
}

function Kpi({ label, value, format, detail, tone }: {
  label: string;
  value: number;
  format: (v: number) => string;
  detail?: string;
  tone?: "ok" | "bad" | "warn";
}) {
  const shown = useAnimatedNumber(value);
  return (
    <div className={`kpi ${tone ? `kpi-${tone}` : ""}`}>
      <div className="kpi-label">{label}</div>
      <div className="kpi-value">{format(shown)}</div>
      {detail && <div className="kpi-detail">{detail}</div>}
    </div>
  );
}

/** The whole organization at a glance, above the per-service cards. */
function Kpis({ services }: { services: ServiceOverview[] }) {
  const now = useNow(5_000);
  const open = useOpenIncidents().data ?? [];
  const healthy = services.filter((s) => healthOf(s, now) === "ok").length;
  const requests = services.reduce((sum, s) => sum + s.requestCount, 0);
  const errors = services.reduce((sum, s) => sum + s.errorCount, 0);
  const rate = requests > 0 ? errors / requests : 0;
  const critical = open.filter((i) => i.severity === "CRITICAL").length;
  return (
    <div className="kpis">
      <Kpi
        label={t("dashboard.kpi.services")}
        value={services.length}
        format={(v) => formatCount(Math.round(v))}
        detail={t("dashboard.kpi.healthy", { count: healthy })}
        tone={healthy === services.length ? "ok" : "warn"}
      />
      <Kpi label={t("dashboard.kpi.requests")} value={requests} format={(v) => formatCount(Math.round(v))} />
      <Kpi
        label={t("dashboard.kpi.errorRate")}
        value={rate}
        format={(v) => (requests === 0 ? "—" : formatPercent(v))}
        tone={rate > ERROR_RATE_THRESHOLD ? "bad" : undefined}
      />
      <Kpi
        label={t("dashboard.kpi.incidents")}
        value={open.length}
        format={(v) => formatCount(Math.round(v))}
        detail={open.length === 0 ? t("dashboard.kpi.allGood") : t("dashboard.kpi.critical", { count: critical })}
        tone={critical > 0 ? "bad" : open.length > 0 ? "warn" : "ok"}
      />
    </div>
  );
}

function ServiceCard({
  service,
  selected,
  onSelect,
  spark,
}: {
  service: ServiceOverview;
  selected: boolean;
  onSelect: () => void;
  spark?: SparklineData;
}) {
  const now = useNow();
  const health = healthOf(service, now);
  return (
    <div className={`card service-card selectable health-${health}${selected ? " is-selected" : ""}`}>
      <div className="head">
        <div>
          <button className="card-select name" aria-pressed={selected} onClick={onSelect}>
            {service.name}
          </button>
          <div className="meta">{t(`env.${service.environment}` as const)}</div>
        </div>
        <span className={`badge ${health}`}>{healthLabel(health)}</span>
      </div>
      <div className="stats">
        <div className="stat">
          <div className="value">{formatCount(service.requestCount)}</div>
          <div className="label">{t("dashboard.requests")}</div>
        </div>
        <div className="stat">
          <div className={`value ${(service.errorRate ?? 0) > ERROR_RATE_THRESHOLD ? "bad" : ""}`}>
            {formatPercent(service.errorRate)}
          </div>
          <div className="label">{t("dashboard.errors")}</div>
        </div>
        <div className="stat">
          <div className={`value ${(service.p95Ms ?? 0) > P95_THRESHOLD_MS ? "bad" : ""}`}>{formatMs(service.p95Ms)}</div>
          <div className="label">{t("dashboard.p95")}</div>
        </div>
      </div>
      {spark && (
        <Sparkline
          requests={spark.requests}
          errorRates={spark.errorRates}
          label={t("dashboard.sparkline", { service: service.name })}
        />
      )}
      <div className="row meta">
        <span>{t("dashboard.lastHeartbeat", { ago: formatAgo(service.lastHeartbeat, now) })}</span>
        <span className="spacer" />
        {service.openIncidents > 0 && (
          <Link
            to={`/incidents?open=true&serviceId=${service.serviceId}`}
            className="badge silent"
            onClick={(e) => e.stopPropagation()}
          >
            {t("dashboard.openIncidents", { count: service.openIncidents })}
          </Link>
        )}
      </div>
    </div>
  );
}

function ServiceCharts({
  service,
  period,
  zoom,
  onZoom,
}: {
  service: ServiceOverview;
  period: PeriodId;
  zoom: Zoom;
  onZoom: (from: number, to: number) => void;
}) {
  const series = useQuery({
    queryKey: ["timeseries", service.serviceId, period, zoom],
    queryFn: () =>
      api<TimeSeries>("/api/metrics/timeseries", {
        query: { serviceId: service.serviceId, ...rangeFor(period, zoom) },
      }),
    refetchInterval: zoom ? false : REFRESH_MS,
  });
  const deployments = useQuery({
    queryKey: ["deployments", service.serviceId, period, zoom],
    queryFn: () =>
      api<Deployment[]>("/api/deployments", { query: { serviceId: service.serviceId, ...rangeFor(period, zoom) } }),
    refetchInterval: zoom ? false : REFRESH_MS,
  });
  // Selections narrower than two buckets would show a single point: the zoom stops there.
  const minSpan = (series.data?.bucketSeconds ?? 60) * 2_000;
  const zoomTo = (from: number, to: number) => onZoom(from, Math.max(to, from + minSpan));

  const points: Point[] = (series.data?.buckets ?? []).map((b) => ({
    t: Date.parse(b.time),
    requests: b.requests,
    errorRate: b.errorRate,
    p95: b.p95Ms,
  }));
  const bucket = series.data ? t("dashboard.bucket", { n: Math.round(series.data.bucketSeconds / 60) }) : undefined;
  const deps = deployments.data ?? [];

  return (
    <section style={{ marginTop: 24 }}>
      <div className="page-header" style={{ marginBottom: 12 }}>
        <h2 style={{ margin: 0 }}>
          {service.name} <span className="meta">{t("dashboard.overTime")}</span>
        </h2>
        <Link to={`/logs?serviceId=${service.serviceId}&level=ERROR`}>{t("dashboard.errorLogs")}</Link>
      </div>
      {series.isError && <div className="error-box">{series.error.message}</div>}
      <div className="grid charts-grid">
        <MetricChart
          title={t("chart.requests")}
          subtitle={bucket}
          data={points}
          dataKey="requests"
          kind="bar"
          color="var(--chart-1)"
          format={(v) => (v === null ? "—" : formatCount(v))}
          deployments={deps}
          syncId="service"
          onZoom={zoomTo}
          current={formatCount(service.requestCount)}
        />
        <MetricChart
          title={t("chart.errorRate")}
          subtitle={bucket}
          data={points}
          dataKey="errorRate"
          kind="line"
          color="var(--chart-2)"
          format={formatPercent}
          deployments={deps}
          syncId="service"
          onZoom={zoomTo}
          threshold={{ value: ERROR_RATE_THRESHOLD, label: t("chart.threshold5") }}
          current={formatPercent(service.errorRate)}
          // Without requests the rate is null: a 0 % rate is a healthy service, not missing data.
          zeroIsData
        />
        <MetricChart
          title={t("chart.p95")}
          subtitle={bucket}
          data={points}
          dataKey="p95"
          kind="line"
          color="var(--chart-3)"
          format={formatMs}
          deployments={deps}
          syncId="service"
          onZoom={zoomTo}
          threshold={{ value: P95_THRESHOLD_MS, label: t("chart.threshold1s") }}
          current={formatMs(service.p95Ms)}
        />
      </div>
      {deps.length > 0 && <p className="meta">{t("dashboard.deploymentsNote")}</p>}
    </section>
  );
}
