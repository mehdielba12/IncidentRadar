import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router";
import { api } from "../api/client";
import type { Service, TraceSummary } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import { Skeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatDateTime, formatMs } from "../lib/format";
import { PERIODS, periodLabel, rangeOf, type PeriodId } from "../lib/period";

const TRACE_PERIODS: PeriodId[] = ["15m", "1h", "6h", "24h"];

/** Requests followed across services (by request id): the slowest or latest, to open as a waterfall. */
export default function TracesPage() {
  const [params, setParams] = useSearchParams();
  const serviceId = params.get("serviceId") ?? "";
  const period: PeriodId = TRACE_PERIODS.find((p) => p === params.get("period")) ?? "1h";
  const errorsOnly = params.get("errors") === "1";
  const sort = params.get("sort") === "recent" ? "recent" : "slowest";
  const minDurationMs = Number(params.get("min") ?? 0) || 0;

  const update = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(changes)) {
      if (v) next.set(k, v);
      else next.delete(k);
    }
    setParams(next, { replace: true });
  };

  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const traces = useQuery({
    queryKey: ["traces", serviceId, period, errorsOnly, sort, minDurationMs],
    queryFn: () =>
      api<TraceSummary[]>("/api/traces", {
        query: { serviceId, ...rangeOf(period), errorsOnly: String(errorsOnly), sort, minDurationMs },
      }),
  });
  const longest = Math.max(1, ...(traces.data ?? []).map((tr) => tr.durationMs));

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.traces")}</h1>
          <div className="meta">{t("traces.subtitle")}</div>
        </div>
      </div>
      <div className="card toolbar" style={{ marginBottom: 14 }}>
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
          {t("common.period")}
          <select value={period} onChange={(e) => update({ period: e.target.value })}>
            {PERIODS.filter((p) => TRACE_PERIODS.includes(p.id)).map((p) => (
              <option key={p.id} value={p.id}>
                {periodLabel(p.id)}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("traces.minDuration")}
          <input
            type="number"
            min={0}
            step={50}
            value={minDurationMs || ""}
            placeholder="0"
            onChange={(e) => update({ min: e.target.value })}
            style={{ width: 100 }}
          />
        </label>
        <label>
          {t("traces.sort")}
          <select value={sort} onChange={(e) => update({ sort: e.target.value === "recent" ? "recent" : "" })}>
            <option value="slowest">{t("traces.slowest")}</option>
            <option value="recent">{t("traces.recent")}</option>
          </select>
        </label>
        <label className="row" style={{ alignSelf: "center", color: "var(--text)" }}>
          <input type="checkbox" checked={errorsOnly} onChange={(e) => update({ errors: e.target.checked ? "1" : "" })} />
          {t("traces.errorsOnly")}
        </label>
      </div>
      {traces.isError && <div className="error-box">{traces.error.message}</div>}
      <div className="card">
        {traces.isPending && <Skeleton height={180} />}
        {traces.isSuccess && traces.data.length === 0 && (
          <EmptyState kind="search" title={t("traces.none")} text={t("traces.noneText")} />
        )}
        {traces.isSuccess && traces.data.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>{t("traces.root")}</th>
                  <th>{t("common.services")}</th>
                  <th>{t("traces.duration")}</th>
                  <th>{t("common.date")}</th>
                </tr>
              </thead>
              <tbody>
                {traces.data.map((tr) => (
                  <tr key={tr.requestId}>
                    <td>
                      <Link to={`/traces/${encodeURIComponent(tr.requestId)}`} className="mono">
                        {tr.rootService} <span className="meta">{tr.rootRoute}</span>
                      </Link>
                      <div className="meta mono">{tr.requestId}</div>
                    </td>
                    <td>
                      <div className="row" style={{ gap: 4, flexWrap: "wrap" }}>
                        {tr.services.map((s) => (
                          <span key={s} className="badge neutral plain">
                            {s}
                          </span>
                        ))}
                        {tr.errors > 0 && <span className="badge silent">{t("traces.errors", { count: tr.errors })}</span>}
                      </div>
                    </td>
                    <td style={{ minWidth: 160 }}>
                      <div className="trace-bar">
                        <span
                          className={tr.errors > 0 ? "error" : ""}
                          style={{ width: `${Math.max(2, (tr.durationMs / longest) * 100)}%` }}
                        />
                      </div>
                      <span className="mono">{formatMs(tr.durationMs)}</span>{" "}
                      <span className="meta">{t("traces.spans", { count: tr.spans })}</span>
                    </td>
                    <td className="mono" style={{ whiteSpace: "nowrap" }}>
                      {formatDateTime(tr.startedAt)}
                    </td>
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
