import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { ErrorDetail, ErrorStatus } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import ErrorTitle from "../components/ErrorTitle";
import MetricChart, { type Point } from "../components/MetricChart";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { isNewError, isRegression, parseStackTrace } from "../lib/errors";
import { formatAgo, formatCount, formatDateTime } from "../lib/format";
import { useNow } from "../lib/hooks";
import { toast } from "../lib/toast";

/** One error group: what it is, where in the code, how often, and the latest occurrences to investigate. */
export default function ErrorPage() {
  const id = Number(useParams().id);
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const queryClient = useQueryClient();
  const now = useNow(30_000);
  const detail = useQuery({
    queryKey: ["error", id],
    queryFn: () => api<ErrorDetail>(`/api/errors/${id}`),
    refetchInterval: 30_000,
  });
  const setStatus = useMutation({
    mutationFn: (status: ErrorStatus) =>
      api<ErrorDetail>(`/api/errors/${id}/status`, { method: "POST", body: { status } }),
    onSuccess: (data) => {
      toast.success(t("errors.statusChanged"));
      queryClient.setQueryData(["error", id], data);
      void queryClient.invalidateQueries({ queryKey: ["errors"] });
    },
  });

  if (detail.isError) {
    const notFound = detail.error instanceof ApiError && detail.error.status === 404;
    return <div className="error-box">{notFound ? t("traces.notFound") : detail.error.message}</div>;
  }
  if (!detail.data) return <PageSkeleton />;
  const d = detail.data;
  const g = d.group;
  const perHour: Point[] = d.perHour.map((b) => ({ t: Date.parse(b.time), count: b.count }));

  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/errors">{t("errors.back")}</Link>
      </div>
      <div className="page-header">
        <div style={{ minWidth: 0 }}>
          <div className="row" style={{ flexWrap: "wrap" }}>
            <h1 className="error-heading">
              <ErrorTitle title={g.title} />
            </h1>
            {isRegression(g) && <span className="badge silent">{t("errors.regression")}</span>}
            {isNewError(g, now) && <span className="badge degraded">{t("errors.new")}</span>}
            <span className={`badge ${g.status === "UNRESOLVED" ? "silent plain" : "neutral"}`}>
              {t(`errors.state.${g.status}` as const)}
            </span>
          </div>
          <div className="meta">
            {g.serviceName}
            {g.culprit && (
              <>
                {" · "}
                <span className="mono">{g.culprit}</span>
              </>
            )}
            {" · "}
            {t("errors.seen", { last: formatAgo(g.lastSeen, now), first: formatAgo(g.firstSeen, now) })}
          </div>
        </div>
        {canEdit && (
          <div className="row">
            {g.status !== "RESOLVED" && (
              <button className="primary" disabled={setStatus.isPending} onClick={() => setStatus.mutate("RESOLVED")}>
                {t("errors.resolve")}
              </button>
            )}
            {g.status !== "IGNORED" && (
              <button disabled={setStatus.isPending} onClick={() => setStatus.mutate("IGNORED")}>
                {t("errors.ignore")}
              </button>
            )}
            {g.status !== "UNRESOLVED" && (
              <button disabled={setStatus.isPending} onClick={() => setStatus.mutate("UNRESOLVED")}>
                {t("errors.reopen")}
              </button>
            )}
          </div>
        )}
      </div>
      {isRegression(g) && g.regressedAt && (
        <div className="notice" style={{ marginBottom: 14 }}>
          {t("errors.regressedHint", { date: formatDateTime(g.regressedAt) })}
        </div>
      )}

      <div className="kpis">
        <div className="card kpi kpi-bad">
          <div className="kpi-label">{t("errors.occurrences24h")}</div>
          <div className="kpi-value">{formatCount(d.occurrences24h)}</div>
        </div>
        <div className="card kpi">
          <div className="kpi-label">{t("errors.occurrences7d")}</div>
          <div className="kpi-value">{formatCount(d.occurrences7d)}</div>
          <div className="kpi-detail">
            {t("errors.total")} : {formatCount(g.occurrences)}
          </div>
        </div>
        <div className="card kpi">
          <div className="kpi-label">{t("errors.firstVersion")}</div>
          <div className="kpi-value mono" style={{ fontSize: 22 }}>
            {g.firstVersion ?? t("common.none")}
          </div>
          {g.lastVersion && g.lastVersion !== g.firstVersion && (
            <div className="kpi-detail">{t("errors.versions", { first: g.firstVersion ?? "?", last: g.lastVersion })}</div>
          )}
        </div>
      </div>

      <MetricChart
        title={t("errors.perHour")}
        data={perHour}
        dataKey="count"
        kind="bar"
        color="var(--chart-2)"
        format={(v) => (v === null ? "—" : formatCount(v))}
        deployments={[]}
      />

      <div className="grid incident-layout" style={{ marginTop: 14 }}>
        <div className="card" style={{ minWidth: 0 }}>
          <h2 style={{ marginTop: 0 }}>{t("errors.stackTrace")}</h2>
          <div className="meta" style={{ marginBottom: 8 }}>
            {t("errors.message")} : <span className="mono">{d.sampleMessage}</span>
          </div>
          {d.stackTrace ? <StackTrace trace={d.stackTrace} /> : <p className="meta">{t("errors.noStackTrace")}</p>}
        </div>
        <div className="card" style={{ alignSelf: "start" }}>
          <h2 style={{ marginTop: 0 }}>{t("errors.latest")}</h2>
          <ol className="occurrence-list">
            {d.occurrences.map((o) => (
              <li key={o.logId}>
                <span className="mono meta">{formatDateTime(o.time)}</span>
                <div className="occurrence-message">{o.message}</div>
                {o.requestId && (
                  <div className="row" style={{ gap: 10 }}>
                    <Link className="meta" to={`/traces/${encodeURIComponent(o.requestId)}`}>
                      {t("logs.viewTrace")}
                    </Link>
                    <Link className="meta" to={`/logs?requestId=${encodeURIComponent(o.requestId)}&period=24h`}>
                      {t("logs.sameRequest")}
                    </Link>
                  </div>
                )}
              </li>
            ))}
          </ol>
        </div>
      </div>
    </>
  );
}

function StackTrace({ trace }: { trace: string }) {
  const [all, setAll] = useState(false);
  const lines = parseStackTrace(trace);
  const hidden = lines.filter((l) => l.kind === "library").length;
  return (
    <>
      <pre className="stack-trace">
        {lines.map((line, i) =>
          line.kind === "library" && !all ? null : (
            <span key={i} className={`st-${line.kind}`}>
              {line.text}
              {"\n"}
            </span>
          ),
        )}
      </pre>
      {hidden > 0 && (
        <button className="link" onClick={() => setAll(!all)} aria-expanded={all}>
          {all ? t("errors.hideLibraryFrames") : t("errors.showLibraryFrames", { count: hidden })}
        </button>
      )}
    </>
  );
}
