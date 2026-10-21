import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { Span, Trace } from "../api/types";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatDateTime, formatMs } from "../lib/format";

const COLORS = 6;

/** Grid lines of the time axis: about 5, on round values. */
function ticks(totalMs: number): number[] {
  const raw = Math.max(1, totalMs) / 5;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 5, 10].map((m) => m * magnitude).find((s) => s >= raw) ?? raw;
  const out: number[] = [];
  for (let v = 0; v <= totalMs; v += step) out.push(v);
  return out;
}

/** One request across services: each measured call as a bar on a common time axis, nested by caller. */
export default function TracePage() {
  const requestId = useParams().requestId ?? "";
  const [selected, setSelected] = useState<number | null>(null);
  const trace = useQuery({
    queryKey: ["trace", requestId],
    queryFn: () => api<Trace>(`/api/traces/${encodeURIComponent(requestId)}`),
  });

  if (trace.isError) {
    const notFound = trace.error instanceof ApiError && trace.error.status === 404;
    return <div className="error-box">{notFound ? t("traces.notFound") : trace.error.message}</div>;
  }
  if (!trace.data) return <PageSkeleton />;

  const data = trace.data;
  const total = Math.max(1, data.durationMs);
  const colorOf = new Map<number, number>();
  for (const s of data.spans) if (!colorOf.has(s.serviceId)) colorOf.set(s.serviceId, colorOf.size % COLORS);
  const span = data.spans.find((s) => s.id === selected) ?? null;
  const errors = data.spans.filter((s) => s.status >= 500).length;

  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/traces">{t("traces.back")}</Link>
      </div>
      <div className="page-header">
        <div>
          <h1 className="mono" style={{ wordBreak: "break-all" }}>
            {data.requestId}
          </h1>
          <div className="meta">
            {t("traces.meta", { date: formatDateTime(data.startedAt), d: formatMs(data.durationMs), count: data.spans.length })}
            {errors > 0 && " · " + t("traces.errors", { count: errors })}
          </div>
        </div>
        <Link className="btn" to={`/logs?requestId=${encodeURIComponent(data.requestId)}&period=24h`}>
          {t("traces.logs")}
        </Link>
      </div>

      <div className="card waterfall" role="table" aria-label={t("traces.waterfall")}>
        <div className="wf-row wf-head" role="row">
          <div className="wf-label" role="columnheader">
            {t("traces.call")}
          </div>
          <div className="wf-track" role="columnheader">
            {ticks(total).map((v) => (
              <span key={v} className="wf-tick" style={{ left: `${(v / total) * 100}%` }}>
                {formatMs(v)}
              </span>
            ))}
          </div>
        </div>
        {data.spans.map((s) => (
          <SpanRow
            key={s.id}
            span={s}
            total={total}
            color={colorOf.get(s.serviceId) ?? 0}
            selected={s.id === selected}
            onSelect={() => setSelected(s.id === selected ? null : s.id)}
          />
        ))}
      </div>

      {span && <SpanDetail span={span} trace={data} />}

      <div className="card" style={{ marginTop: 14 }}>
        <h2 style={{ marginTop: 0 }}>{t("traces.traceLogs", { count: data.logs.length })}</h2>
        {data.logs.length === 0 ? (
          <p className="meta">{t("traces.noLogs")}</p>
        ) : (
          <ol className="history timeline">
            {data.logs.map((l) => {
              const offset = Date.parse(l.timestamp) - Date.parse(data.startedAt);
              return (
                <li key={l.id} className="tl-log">
                  <span className="mono meta">+{formatMs(Math.max(0, offset))}</span>
                  <div className="row" style={{ gap: 6 }}>
                    <span className={`badge ${l.level}`}>{l.level}</span>
                    <span className="meta">{l.serviceName}</span>
                    <span className="mono" style={{ wordBreak: "break-word" }}>
                      {l.message}
                    </span>
                  </div>
                </li>
              );
            })}
          </ol>
        )}
      </div>
    </>
  );
}

function SpanRow(props: { span: Span; total: number; color: number; selected: boolean; onSelect: () => void }) {
  const { span: s, total } = props;
  const left = (s.startOffsetMs / total) * 100;
  const width = Math.max(0.5, (s.durationMs / total) * 100);
  const failed = s.status >= 500;
  // The duration goes after the bar, or before it near the right edge, or inside a wide bar that ends there.
  const end = left + width;
  const labelInside = end > 80 && width > 25;
  const labelStyle = labelInside
    ? { right: `calc(${100 - end}% + 6px)` }
    : end > 80
      ? { right: `calc(${100 - left}% + 6px)` }
      : { left: `calc(${end}% + 6px)` };
  return (
    <div
      className={`wf-row${props.selected ? " selected" : ""}`}
      role="row"
      tabIndex={0}
      aria-selected={props.selected}
      onClick={props.onSelect}
      onKeyDown={(e) => (e.key === "Enter" || e.key === " ") && (e.preventDefault(), props.onSelect())}
    >
      <div className="wf-label" role="cell" style={{ paddingLeft: 8 + s.depth * 16 }}>
        <span className={`wf-swatch c${props.color}`} aria-hidden="true" />
        <strong>{s.serviceName}</strong>
        <span className="meta mono wf-route">{s.route}</span>
      </div>
      <div className="wf-track" role="cell">
        <span
          className={`wf-bar c${props.color}${failed ? " failed" : ""}`}
          style={{ left: `${left}%`, width: `${width}%` }}
          title={`${s.serviceName} ${s.route} · ${formatMs(s.durationMs)} · ${s.status}`}
        />
        <span className={`wf-duration mono${labelInside ? " inside" : ""}`} style={labelStyle}>
          {formatMs(s.durationMs)}
          {failed && ` · ${s.status}`}
        </span>
      </div>
    </div>
  );
}

function SpanDetail({ span, trace }: { span: Span; trace: Trace }) {
  const children = trace.spans.filter((s) => s.parentId === span.id);
  const inChildren = children.reduce((sum, c) => sum + c.durationMs, 0);
  const self = Math.max(0, span.durationMs - inChildren);
  const parent = trace.spans.find((s) => s.id === span.parentId);
  return (
    <div className="card" style={{ marginTop: 14 }}>
      <h2 style={{ marginTop: 0 }}>
        {span.serviceName} <span className="mono meta">{span.route}</span>
      </h2>
      <dl className="detail">
        <dt>{t("traces.status")}</dt>
        <dd>
          <span className={`badge ${span.status >= 500 ? "silent" : span.status >= 400 ? "degraded" : "ok"}`}>{span.status}</span>
        </dd>
        <dt>{t("traces.duration")}</dt>
        <dd className="mono">{formatMs(span.durationMs)}</dd>
        <dt>{t("traces.start")}</dt>
        <dd className="mono">+{formatMs(span.startOffsetMs)}</dd>
        <dt>{t("traces.self")}</dt>
        <dd className="mono">{formatMs(self)}</dd>
        <dt>{t("traces.calledBy")}</dt>
        <dd>{parent ? parent.serviceName : t("traces.rootCall")}</dd>
      </dl>
    </div>
  );
}
