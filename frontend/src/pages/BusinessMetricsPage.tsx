import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { api } from "../api/client";
import type { BusinessMetric } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import { SkeletonCards } from "../components/Feedback";
import { t } from "../i18n";
import { formatAgo } from "../lib/format";
import { useNow } from "../lib/hooks";
import { formatMetric, metricChange, metricLabel } from "../lib/business";

/** Business metrics: what the applications do (orders, payments…), against the same hour the day before. */
export default function BusinessMetricsPage() {
  const metrics = useQuery({
    queryKey: ["business-metrics"],
    queryFn: () => api<BusinessMetric[]>("/api/business-metrics"),
    refetchInterval: 30_000,
  });
  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.business")}</h1>
          <div className="meta">{t("business.subtitle")}</div>
        </div>
      </div>
      {metrics.isError && <div className="error-box">{metrics.error.message}</div>}
      {metrics.isPending && <SkeletonCards count={3} height={150} />}
      {metrics.isSuccess && metrics.data.length === 0 && (
        <div className="card">
          <EmptyState kind="chart" title={t("business.none")} text={t("business.noneText")} />
          <pre className="code-sample">{`// Java (client IncidentRadar)\nincidentRadar.metric("orders", 1);\nincidentRadar.metric("order_amount", order.total());\n\n// HTTP\n{"type": "metric", "name": "orders", "value": 1, ...}`}</pre>
        </div>
      )}
      {metrics.isSuccess && metrics.data.length > 0 && (
        <div className="grid uptime-grid">
          {metrics.data.map((m) => (
            <MetricCard key={`${m.serviceId}/${m.name}`} metric={m} />
          ))}
        </div>
      )}
    </>
  );
}

function MetricCard({ metric: m }: { metric: BusinessMetric }) {
  const now = useNow(30_000);
  const change = metricChange(m.lastHour, m.sameHourBefore);
  return (
    <Link to={`/business/${m.serviceId}/${encodeURIComponent(m.name)}`} className="card uptime-card business-card">
      <div className="row">
        <strong className="uptime-name">{metricLabel(m)}</strong>
        <span className="spacer" />
        <span className="meta">{m.serviceName}</span>
      </div>
      <div className="row" style={{ alignItems: "baseline", gap: 10 }}>
        <span className="business-value">{formatMetric(m.lastHour, m.unit)}</span>
        <span className="meta">{t(m.aggregation === "AVG" ? "business.lastHourAvg" : "business.lastHour")}</span>
      </div>
      {change !== null && (
        <div className={`business-change ${change < -0.2 ? "down" : change > 0.2 ? "up" : ""}`}>
          {t("business.vsYesterday", { change: `${change > 0 ? "+" : ""}${Math.round(change * 100)} %` })}
        </div>
      )}
      <MetricStrip values={m.strip} label={t("business.stripLabel", { name: metricLabel(m) })} />
      <div className="meta">{t("business.lastSeen", { ago: formatAgo(m.lastSeen, now) })}</div>
    </Link>
  );
}

function MetricStrip({ values, label }: { values: (number | null)[]; label: string }) {
  const max = Math.max(1, ...values.map((v) => v ?? 0));
  const width = 100 / Math.max(values.length, 1);
  return (
    <svg className="latency-strip" viewBox="0 0 100 28" preserveAspectRatio="none" role="img" aria-label={label}>
      {values.map((v, i) => {
        const height = v === null || v === 0 ? 0.8 : Math.max(2, (v / max) * 26);
        return <rect key={i} x={i * width + width * 0.15} y={28 - height} width={width * 0.7} height={height} rx={0.6} className="ok" />;
      })}
    </svg>
  );
}
