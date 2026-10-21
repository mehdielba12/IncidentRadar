import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router";
import { api } from "../api/client";
import type { AlertRule, UptimeCheck } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { EmptyState } from "../components/EmptyState";
import { SkeletonCards } from "../components/Feedback";
import LatencyStrip from "../components/LatencyStrip";
import UptimeForm from "../components/UptimeForm";
import { t } from "../i18n";
import { formatAgo, formatDuration, formatMs, formatPercent } from "../lib/format";
import { useNow } from "../lib/hooks";
import { toast } from "../lib/toast";
import { UPTIME_TONE } from "../lib/uptime";

/** Uptime checks: the state of each URL, its availability, and its latest response times. */
export default function UptimePage() {
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const queryClient = useQueryClient();
  const [adding, setAdding] = useState(false);
  const checks = useQuery({
    queryKey: ["uptime"],
    queryFn: () => api<UptimeCheck[]>("/api/uptime"),
    refetchInterval: 15_000,
  });
  const rules = useQuery({ queryKey: ["rules"], queryFn: () => api<AlertRule[]>("/api/rules") });
  const failures = rules.data?.find((r) => r.type === "UPTIME")?.threshold ?? 3;
  const down = checks.data?.filter((c) => c.state === "DOWN").length ?? 0;
  const up = checks.data?.filter((c) => c.state === "UP").length ?? 0;

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.uptime")}</h1>
          <div className="meta">{t("uptime.subtitle")}</div>
        </div>
        {canEdit && !adding && (
          <button className="primary" onClick={() => setAdding(true)}>
            {t("uptime.new")}
          </button>
        )}
      </div>
      {adding && (
        <div className="card" style={{ marginBottom: 14 }}>
          <div className="row" style={{ marginBottom: 8 }}>
            <h2 style={{ margin: 0 }}>{t("uptime.new")}</h2>
            <span className="spacer" />
            <button className="link" onClick={() => setAdding(false)}>
              {t("common.cancel")}
            </button>
          </div>
          <UptimeForm
            onSaved={() => {
              toast.success(t("uptime.created"));
              setAdding(false);
              void queryClient.invalidateQueries({ queryKey: ["uptime"] });
            }}
          />
          <p className="meta" style={{ marginBottom: 0 }}>
            {t("uptime.ruleHint", { count: failures })}
          </p>
        </div>
      )}
      {checks.isError && <div className="error-box">{checks.error.message}</div>}
      {checks.isPending && <SkeletonCards count={3} height={150} />}
      {checks.isSuccess && checks.data.length === 0 && !adding && (
        <div className="card">
          <EmptyState
            kind="target"
            title={t("uptime.none")}
            text={t("uptime.noneText")}
            action={
              canEdit && (
                <button className="primary" onClick={() => setAdding(true)}>
                  {t("uptime.new")}
                </button>
              )
            }
          />
        </div>
      )}
      {checks.isSuccess && checks.data.length > 0 && (
        <>
          <div className="row meta" style={{ marginBottom: 10, gap: 14 }}>
            <span>
              <span className="status-dot ok inline" aria-hidden="true" /> {t("uptime.summaryUp", { count: up })}
            </span>
            {down > 0 && (
              <span>
                <span className="status-dot silent inline" aria-hidden="true" /> {t("uptime.summaryDown", { count: down })}
              </span>
            )}
          </div>
          <div className="grid uptime-grid">
            {checks.data.map((check) => (
              <CheckCard key={check.id} check={check} />
            ))}
          </div>
        </>
      )}
    </>
  );
}

function CheckCard({ check }: { check: UptimeCheck }) {
  const now = useNow(15_000);
  return (
    <Link to={`/uptime/${check.id}`} className={`card uptime-card state-${check.state}`}>
      <div className="row">
        <span className={`badge ${UPTIME_TONE[check.state]}${check.state === "DOWN" ? " pulse" : ""}`}>
          {t(`uptime.state.${check.state}` as const)}
        </span>
        <strong className="uptime-name">{check.name}</strong>
        <span className="spacer" />
        <span className="meta">{check.serviceName}</span>
      </div>
      <div className="meta mono uptime-url">
        {check.method} {check.url}
      </div>
      <LatencyStrip points={check.recent} label={t("uptime.recentLabel", { name: check.name })} />
      <div className="uptime-figures">
        <div>
          <div className="kpi-label">{t("uptime.availability24h")}</div>
          <strong>{formatPercent(check.availability24h)}</strong>
        </div>
        <div>
          <div className="kpi-label">{t("uptime.availability7d")}</div>
          <strong>{formatPercent(check.availability7d)}</strong>
        </div>
        <div>
          <div className="kpi-label">{t("uptime.latencyShort")}</div>
          <strong>{formatMs(check.averageLatency24h)}</strong>
        </div>
      </div>
      <div className="meta">
        {check.state === "DOWN" && check.downSince
          ? t("uptime.downSince", { ago: formatAgo(check.downSince, now) })
          : check.last
            ? t("uptime.lastCheck", { ago: formatAgo(check.last.time, now) })
            : t("uptime.every", { d: formatDuration(check.intervalSeconds) })}
        {check.state === "DOWN" && check.last?.error && <span className="uptime-error"> · {check.last.error}</span>}
      </div>
    </Link>
  );
}
