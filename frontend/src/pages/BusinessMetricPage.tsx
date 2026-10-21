import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { Link, useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { BusinessMetric, MetricSeries } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import BusinessChart, { previousLabel as previousLabelOf } from "../components/BusinessChart";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatMetric, metricChange, metricLabel } from "../lib/business";
import { toast } from "../lib/toast";

/** One business metric over 24 hours or 7 days, with the period before drawn behind it. */
export default function BusinessMetricPage() {
  const params = useParams();
  const serviceId = Number(params.serviceId);
  const name = params.name ?? "";
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const [hours, setHours] = useState(24);
  const series = useQuery({
    queryKey: ["business-metric", serviceId, name, hours],
    queryFn: () => api<MetricSeries>(`/api/business-metrics/${serviceId}/${encodeURIComponent(name)}`, { query: { hours } }),
    refetchInterval: 60_000,
  });

  if (series.isError) {
    const notFound = series.error instanceof ApiError && series.error.status === 404;
    return <div className="error-box">{notFound ? t("traces.notFound") : series.error.message}</div>;
  }
  if (!series.data) return <PageSkeleton />;
  const s = series.data;
  const m = s.metric;
  const sum = (key: "value" | "previous") => s.points.reduce((acc, p) => acc + (p[key] ?? 0), 0);
  const total = m.aggregation === "AVG" ? null : sum("value");
  const before = m.aggregation === "AVG" ? null : sum("previous");
  const change = metricChange(total, before);
  const previousLabel = previousLabelOf(s);

  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/business">{t("business.back")}</Link>
      </div>
      <div className="page-header">
        <div>
          <h1>{metricLabel(m)}</h1>
          <div className="meta mono">
            {m.serviceName} · {m.name} · {m.aggregation === "AVG" ? t("business.gauge") : t("business.counter")}
          </div>
        </div>
        <div className="segmented" role="group" aria-label={t("common.period")}>
          {[24, 168].map((h) => (
            <button key={h} aria-pressed={hours === h} onClick={() => setHours(h)}>
              {h === 24 ? t("uptime.period24h") : t("uptime.period7d")}
            </button>
          ))}
        </div>
      </div>

      <div className="kpis">
        <div className="card kpi">
          <div className="kpi-label">{t("business.lastHour")}</div>
          <div className="kpi-value">{formatMetric(m.lastHour, m.unit)}</div>
          <div className="kpi-detail">{t("business.sameHourBefore", { value: formatMetric(m.sameHourBefore, m.unit) })}</div>
        </div>
        {total !== null && (
          <div className={`card kpi ${change !== null && change < -0.2 ? "kpi-bad" : ""}`}>
            <div className="kpi-label">{t("business.periodTotal")}</div>
            <div className="kpi-value">{formatMetric(total, m.unit)}</div>
            <div className="kpi-detail">
              {previousLabel} : {formatMetric(before, m.unit)}
              {change !== null && ` (${change > 0 ? "+" : ""}${Math.round(change * 100)} %)`}
            </div>
          </div>
        )}
      </div>

      <div className="card">
        <h2 style={{ marginTop: 0 }}>{t("business.chart", { bucket: s.bucketMinutes })}</h2>
        <BusinessChart series={s} />
      </div>

      <div className="grid charts-grid" style={{ marginTop: 14 }}>
        {canEdit && <DefinitionForm metric={m} />}
        <div className="card">
          <h2 style={{ marginTop: 0 }}>{t("business.alertTitle")}</h2>
          <p className="meta">{t("business.alertText", { name: m.name })}</p>
          <Link className="btn" to="/rules">
            {t("business.alertLink")}
          </Link>
        </div>
      </div>
    </>
  );
}

function DefinitionForm({ metric }: { metric: BusinessMetric }) {
  const queryClient = useQueryClient();
  const [form, setForm] = useState({ label: metric.label, unit: metric.unit, aggregation: metric.aggregation });
  const save = useMutation({
    mutationFn: () =>
      api(`/api/business-metrics/${metric.serviceId}/${encodeURIComponent(metric.name)}`, { method: "PUT", body: form }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      void queryClient.invalidateQueries({ queryKey: ["business-metric"] });
      void queryClient.invalidateQueries({ queryKey: ["business-metrics"] });
    },
    onError: (e) => toast.error(e.message),
  });
  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }
  return (
    <form className="card grid" style={{ gap: 10 }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{t("business.settings")}</h2>
      <div className="toolbar">
        <label style={{ flex: 1 }}>
          {t("business.label")}
          <input maxLength={100} value={form.label} placeholder={metric.name} onChange={(e) => setForm({ ...form, label: e.target.value })} />
        </label>
        <label>
          {t("business.unit")}
          <input maxLength={20} value={form.unit} placeholder="MAD" onChange={(e) => setForm({ ...form, unit: e.target.value })} style={{ width: 90 }} />
        </label>
        <label>
          {t("business.aggregation")}
          <select value={form.aggregation} onChange={(e) => setForm({ ...form, aggregation: e.target.value === "AVG" ? "AVG" : "SUM" })}>
            <option value="SUM">{t("business.counter")}</option>
            <option value="AVG">{t("business.gauge")}</option>
          </select>
        </label>
      </div>
      <p className="meta" style={{ margin: 0 }}>
        {t("business.aggregationHelp")}
      </p>
      <div>
        <button className="primary" type="submit" disabled={save.isPending}>
          {t("common.save")}
        </button>
      </div>
    </form>
  );
}
