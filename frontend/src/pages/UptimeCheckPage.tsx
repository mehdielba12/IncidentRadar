import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { UptimeCheck, UptimeHistory } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import LatencyStrip from "../components/LatencyStrip";
import MetricChart, { type Point } from "../components/MetricChart";
import { PageSkeleton } from "../components/Feedback";
import UptimeForm from "../components/UptimeForm";
import { t } from "../i18n";
import { formatAgo, formatDateTime, formatDuration, formatMs, formatPercent } from "../lib/format";
import { useNow } from "../lib/hooks";
import { toast } from "../lib/toast";
import { UPTIME_TONE } from "../lib/uptime";

/** One uptime check: its state, response time and availability over 24 h or 7 days, and its failures. */
export default function UptimeCheckPage() {
  const id = Number(useParams().id);
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const now = useNow(15_000);
  const [hours, setHours] = useState(24);
  const [editing, setEditing] = useState(false);

  const check = useQuery({
    queryKey: ["uptime", id],
    queryFn: () => api<UptimeCheck>(`/api/uptime/${id}`),
    refetchInterval: 15_000,
  });
  const history = useQuery({
    queryKey: ["uptime", id, "history", hours],
    queryFn: () => api<UptimeHistory>(`/api/uptime/${id}/history`, { query: { hours } }),
    refetchInterval: 30_000,
  });
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ["uptime"] });
  const toggle = useMutation({
    mutationFn: (c: UptimeCheck) =>
      api<UptimeCheck>(`/api/uptime/${c.id}`, { method: "PUT", body: { ...c, enabled: !c.enabled } }),
    onSuccess: refresh,
  });
  const remove = useMutation({
    mutationFn: () => api<void>(`/api/uptime/${id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("uptime.deleted"));
      queryClient.removeQueries({ queryKey: ["uptime", id] });
      refresh();
      navigate("/uptime");
    },
  });

  if (check.isError) {
    const notFound = check.error instanceof ApiError && check.error.status === 404;
    return <div className="error-box">{notFound ? t("traces.notFound") : check.error.message}</div>;
  }
  if (!check.data) return <PageSkeleton />;
  const c = check.data;

  const buckets = history.data?.buckets ?? [];
  const latency: Point[] = buckets.map((b) => ({ t: Date.parse(b.time), latency: b.averageLatencyMs, max: b.maxLatencyMs }));
  const availability: Point[] = buckets.map((b) => ({
    t: Date.parse(b.time),
    availability: b.checks ? (b.checks - b.failures) / b.checks : null,
  }));

  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/uptime">{t("uptime.back")}</Link>
      </div>
      <div className="page-header">
        <div>
          <div className="row">
            <h1>{c.name}</h1>
            <span className={`badge ${UPTIME_TONE[c.state]}${c.state === "DOWN" ? " pulse" : ""}`}>
              {t(`uptime.state.${c.state}` as const)}
            </span>
          </div>
          <div className="meta mono" style={{ overflowWrap: "anywhere" }}>
            {c.method} {c.url}
          </div>
          <div className="meta">
            {c.serviceName} · {t("uptime.every", { d: formatDuration(c.intervalSeconds) })}
            {c.state === "DOWN" && c.downSince && ` · ${t("uptime.downSince", { ago: formatAgo(c.downSince, now) })}`}
            {c.state !== "DOWN" && c.last && ` · ${t("uptime.lastCheck", { ago: formatAgo(c.last.time, now) })}`}
          </div>
        </div>
        {canEdit && (
          <div className="row">
            <button onClick={() => toggle.mutate(c)} disabled={toggle.isPending}>
              {c.enabled ? t("uptime.pause") : t("uptime.resume")}
            </button>
            <button onClick={() => setEditing(!editing)} aria-expanded={editing}>
              {t("uptime.edit")}
            </button>
            <button
              className="danger"
              disabled={remove.isPending}
              onClick={() => window.confirm(t("uptime.deleteConfirm", { name: c.name })) && remove.mutate()}
            >
              {t("uptime.delete")}
            </button>
          </div>
        )}
      </div>

      {editing && (
        <div className="card" style={{ marginBottom: 14 }}>
          <UptimeForm
            initial={c}
            onSaved={() => {
              toast.success(t("common.saved"));
              setEditing(false);
              refresh();
            }}
          />
        </div>
      )}

      <div className="kpis">
        <div className={`card kpi ${c.state === "DOWN" ? "kpi-bad" : "kpi-ok"}`}>
          <div className="kpi-label">{t("uptime.availability24h")}</div>
          <div className="kpi-value">{formatPercent(c.availability24h)}</div>
        </div>
        <div className="card kpi">
          <div className="kpi-label">{t("uptime.availability7d")}</div>
          <div className="kpi-value">{formatPercent(c.availability7d)}</div>
        </div>
        <div className="card kpi">
          <div className="kpi-label">{t("uptime.latency")}</div>
          <div className="kpi-value">{formatMs(c.averageLatency24h)}</div>
          <LatencyStrip points={c.recent} label={t("uptime.recentLabel", { name: c.name })} />
        </div>
      </div>

      <div className="row" style={{ marginBottom: 10 }}>
        <div className="segmented" role="group" aria-label={t("common.period")}>
          {[24, 168].map((h) => (
            <button key={h} className={hours === h ? "active" : ""} aria-pressed={hours === h} onClick={() => setHours(h)}>
              {h === 24 ? t("uptime.period24h") : t("uptime.period7d")}
            </button>
          ))}
        </div>
      </div>
      <div className="grid charts-grid">
        <MetricChart
          title={t("uptime.responseTime")}
          data={latency}
          dataKey="latency"
          kind="line"
          color="var(--chart-1)"
          format={formatMs}
          deployments={[]}
          syncId="uptime"
        />
        <MetricChart
          title={t("uptime.availabilityChart")}
          data={availability}
          dataKey="availability"
          kind="line"
          color="var(--ok)"
          format={formatPercent}
          deployments={[]}
          zeroIsData
          domain={[0, 1]}
          syncId="uptime"
        />
      </div>

      <div className="card" style={{ marginTop: 14 }}>
        <h2 style={{ marginTop: 0 }}>{t("uptime.failures")}</h2>
        {history.data && history.data.failures.length === 0 && <p className="meta">{t("uptime.noFailure")}</p>}
        {history.data && history.data.failures.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>{t("common.date")}</th>
                  <th>{t("uptime.status")}</th>
                  <th>{t("uptime.error")}</th>
                </tr>
              </thead>
              <tbody>
                {history.data.failures.map((f) => (
                  <tr key={f.time}>
                    <td className="mono" style={{ whiteSpace: "nowrap" }}>
                      {formatDateTime(f.time)}
                    </td>
                    <td>{f.statusCode ?? t("common.none")}</td>
                    <td>{f.error}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </>
  );
}
