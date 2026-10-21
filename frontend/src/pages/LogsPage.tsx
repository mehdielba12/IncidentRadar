import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { useMemo, useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { api } from "../api/client";
import type { LogEntry, LogPage, Service } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import LogHistogram from "../components/LogHistogram";
import { Skeleton } from "../components/Feedback";
import { CopyBox } from "../components/Onboarding";
import { t } from "../i18n";
import { downloadFile, extractJson, loadViews, saveViews, toCsv, type SavedView } from "../lib/export";
import { formatCount, formatDateTime, formatTime } from "../lib/format";
import { PERIODS, periodLabel, rangeOf, type PeriodId } from "../lib/period";
import { toast } from "../lib/toast";

const PAGE_SIZES = [50, 100, 200] as const;
const LEVELS = ["", "ERROR", "WARN", "INFO", "DEBUG", "TRACE"] as const;
const LEVEL_ORDER: Record<string, number> = { ERROR: 0, WARN: 1, INFO: 2, DEBUG: 3, TRACE: 4 };
/** Logs exported at most, page after page (the API returns 200 per page). */
const EXPORT_MAX = 2_000;
/** Context of a log: the same service, this long before and after it. */
const CONTEXT_MS = 2 * 60_000;
const FILTER_KEYS = ["serviceId", "level", "q", "requestId", "period", "from", "to"];

type SortKey = "date" | "service" | "level";

/** Filters live in the URL, so a search can be shared, saved as a view or linked from the dashboard. */
export default function LogsPage() {
  const [params, setParams] = useSearchParams();
  const serviceId = params.get("serviceId") ?? "";
  const level = params.get("level") ?? "";
  const q = params.get("q") ?? "";
  const requestId = params.get("requestId") ?? "";
  const period = (params.get("period") as PeriodId | null) ?? "1h";
  const page = Number(params.get("page") ?? 0);
  const size = PAGE_SIZES.find((s) => String(s) === params.get("size")) ?? 50;
  // A time window chosen on the histogram replaces the period until it is cleared.
  const customFrom = params.get("from");
  const customTo = params.get("to");
  const custom = customFrom && customTo ? { from: customFrom, to: customTo } : null;
  // Computed when a request is sent, so refreshes and the live tail always end now.
  const range = () => custom ?? rangeOf(period);

  const [text, setText] = useState(q);
  const [selected, setSelected] = useState<LogEntry | null>(null);
  // Live tail: the first page refreshes every 5 s, like `tail -f`.
  const [live, setLive] = useState(false);
  const [sort, setSort] = useState<{ key: SortKey; desc: boolean }>({ key: "date", desc: true });
  const [exporting, setExporting] = useState(false);

  function update(changes: Record<string, string>) {
    const next = new URLSearchParams(params);
    for (const [key, value] of Object.entries(changes)) {
      if (value) next.set(key, value);
      else next.delete(key);
    }
    if (!("page" in changes)) next.delete("page");
    setParams(next);
    setSelected(null);
  }

  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const logs = useQuery({
    queryKey: ["logs", serviceId, level, q, requestId, period, page, size, customFrom, customTo],
    queryFn: () =>
      api<LogPage>("/api/logs", {
        query: { serviceId, level, q, requestId, page, size, ...range() },
      }),
    placeholderData: keepPreviousData,
    refetchInterval: live && page === 0 ? 5_000 : false,
  });

  const total = logs.data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / size));
  // Sorting reorders the page shown; the API always pages newest first.
  const rows = useMemo(() => {
    const items = [...(logs.data?.items ?? [])];
    const compare = (a: LogEntry, b: LogEntry) =>
      sort.key === "service"
        ? a.serviceName.localeCompare(b.serviceName)
        : sort.key === "level"
          ? (LEVEL_ORDER[a.level] ?? 9) - (LEVEL_ORDER[b.level] ?? 9)
          : Date.parse(a.timestamp) - Date.parse(b.timestamp);
    return items.sort((a, b) => (sort.desc ? -compare(a, b) : compare(a, b)) || b.id - a.id);
  }, [logs.data, sort]);

  function search(event: FormEvent) {
    event.preventDefault();
    update({ q: text.trim() });
  }

  async function exportCsv() {
    setExporting(true);
    try {
      const all: LogEntry[] = [];
      for (let p = 0; all.length < Math.min(total, EXPORT_MAX); p++) {
        const chunk = await api<LogPage>("/api/logs", {
          query: { serviceId, level, q, requestId, page: p, size: 200, ...range() },
        });
        all.push(...chunk.items);
        if (chunk.items.length < 200) break;
      }
      const csv = toCsv(
        [t("common.date"), t("common.service"), t("common.level"), t("logs.requestId"), t("common.message")],
        all.slice(0, EXPORT_MAX).map((l) => [l.timestamp, l.serviceName, l.level, l.requestId, l.message]),
      );
      downloadFile(`logs-${new Date().toISOString().slice(0, 19).replaceAll(":", "")}.csv`, csv);
      toast.success(t("logs.exported", { count: Math.min(all.length, EXPORT_MAX) }));
    } catch (e) {
      toast.error(e instanceof Error ? e.message : String(e));
    } finally {
      setExporting(false);
    }
  }

  const header = (key: SortKey, label: string) => (
    <th aria-sort={sort.key === key ? (sort.desc ? "descending" : "ascending") : "none"}>
      <button
        className="sort-button"
        onClick={() => setSort({ key, desc: sort.key === key ? !sort.desc : key === "date" })}
      >
        {label}
        <span className="sort-arrow" aria-hidden="true">
          {sort.key === key ? (sort.desc ? "↓" : "↑") : "↕"}
        </span>
      </button>
    </th>
  );

  return (
    <>
      <div className="page-header">
        <h1>{t("nav.logs")}</h1>
        <div className="row">
          <label className="switch">
            <input type="checkbox" checked={live} onChange={(e) => setLive(e.target.checked)} />
            <span className="switch-track" aria-hidden="true" />
            {t("logs.live")}
            {live && <span className="live-dot" aria-hidden="true" />}
          </label>
          <button onClick={() => void exportCsv()} disabled={exporting || total === 0}>
            {exporting ? t("logs.exporting") : t("logs.export")}
          </button>
        </div>
      </div>

      <form className="card toolbar" onSubmit={search} style={{ marginBottom: 10 }}>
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
          {t("common.level")}
          <select value={level} onChange={(e) => update({ level: e.target.value })}>
            {LEVELS.map((l) => (
              <option key={l} value={l}>
                {l || t("common.all")}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("common.period")}
          <select value={period} onChange={(e) => update({ period: e.target.value, from: "", to: "" })}>
            {PERIODS.map((p) => (
              <option key={p.id} value={p.id}>
                {periodLabel(p.id)}
              </option>
            ))}
          </select>
        </label>
        <label style={{ flex: "1 1 220px" }}>
          {t("logs.searchMessage")}
          <input
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder={t("logs.searchPlaceholder")}
            maxLength={200}
          />
        </label>
        <button className="primary" type="submit">
          {t("common.search")}
        </button>
        {requestId && (
          <span className="badge neutral plain">
            {t("logs.request")} <code>{requestId}</code>
            <button
              type="button"
              className="link"
              onClick={() => update({ requestId: "" })}
              aria-label={t("logs.removeFilter")}
            >
              ✕
            </button>
          </span>
        )}
      </form>

      <SavedViews params={params} onApply={(query) => setParams(new URLSearchParams(query))} />

      {custom && (
        <div className="zoom-chip" role="status" style={{ marginBottom: 10 }}>
          {t("dashboard.zoomed", { from: formatDateTime(custom.from), to: formatDateTime(custom.to) })}
          <button className="link" onClick={() => update({ from: "", to: "" })}>
            {t("dashboard.resetZoom")}
          </button>
        </div>
      )}
      <LogHistogram
        cacheKey={[serviceId, q, requestId, period, customFrom, customTo]}
        query={() => ({ serviceId, q, requestId, ...range() })}
        onRange={(from, to) => update({ from: new Date(from).toISOString(), to: new Date(to).toISOString() })}
      />

      {logs.isError && <div className="error-box">{logs.error.message}</div>}

      <div className={`grid logs-layout${selected ? " with-detail" : ""}`}>
        <div className="card">
          {logs.isPending ? (
            <div className="grid" style={{ gap: 10 }}>
              {Array.from({ length: 8 }, (_, i) => (
                <Skeleton key={i} height={18} />
              ))}
            </div>
          ) : logs.isSuccess && total === 0 ? (
            <EmptyState kind="search" title={t("logs.none")} text={t("logs.noneText")} />
          ) : (
            <div className="table-wrap">
              <table className="logs-table">
                <thead>
                  <tr>
                    {header("date", t("common.date"))}
                    {header("service", t("common.service"))}
                    {header("level", t("common.level"))}
                    <th>{t("common.message")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((log) => (
                    <tr
                      key={log.id}
                      className={`clickable level-row-${log.level} ${selected?.id === log.id ? "selected" : ""}`}
                      onClick={() => setSelected(log)}
                      onKeyDown={(e) => e.key === "Enter" && setSelected(log)}
                      tabIndex={0}
                    >
                      <td className="mono" style={{ whiteSpace: "nowrap" }}>
                        {formatDateTime(log.timestamp)}
                      </td>
                      <td>{log.serviceName}</td>
                      <td>
                        <span className={`badge ${log.level}`}>{log.level}</span>
                      </td>
                      <td className="message" title={log.message}>
                        {log.message}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <div className="pager">
            <span>{t("logs.results", { count: total })}</span>
            <div className="row">
              <label className="inline-label">
                {t("logs.perPage")}
                <select value={size} onChange={(e) => update({ size: e.target.value })}>
                  {PAGE_SIZES.map((s) => (
                    <option key={s} value={s}>
                      {s}
                    </option>
                  ))}
                </select>
              </label>
              <button disabled={page === 0} onClick={() => update({ page: String(page - 1) })}>
                {t("logs.previous")}
              </button>
              <span>{t("logs.page", { page: page + 1, pages: formatCount(pages) })}</span>
              <button disabled={page + 1 >= pages} onClick={() => update({ page: String(page + 1) })}>
                {t("logs.next")}
              </button>
            </div>
          </div>
        </div>

        {selected && (
          <LogDetail
            log={selected}
            onClose={() => setSelected(null)}
            onRequest={(id) => update({ requestId: id })}
            onSelect={setSelected}
          />
        )}
      </div>
    </>
  );
}

function SavedViews({ params, onApply }: { params: URLSearchParams; onApply: (query: string) => void }) {
  const [views, setViews] = useState<SavedView[]>(() => loadViews("logs"));
  const current = new URLSearchParams(
    [...params.entries()].filter(([key, value]) => FILTER_KEYS.includes(key) && value),
  ).toString();

  function save() {
    const name = window.prompt(t("logs.viewName"))?.trim();
    if (!name) return;
    const next = [...views.filter((v) => v.name !== name), { name, query: current }];
    setViews(next);
    saveViews("logs", next);
    toast.success(t("logs.viewSaved", { name }));
  }

  function remove(name: string) {
    const next = views.filter((v) => v.name !== name);
    setViews(next);
    saveViews("logs", next);
  }

  return (
    <div className="saved-views" aria-label={t("logs.views")}>
      <span className="meta">{t("logs.views")}</span>
      {views.map((view) => (
        <span key={view.name} className={`view-chip ${view.query === current ? "active" : ""}`}>
          <button className="link" onClick={() => onApply(view.query)}>
            {view.name}
          </button>
          <button className="link remove" aria-label={t("logs.removeView", { name: view.name })} onClick={() => remove(view.name)}>
            ✕
          </button>
        </span>
      ))}
      <button className="link" onClick={save} disabled={!current}>
        + {t("logs.saveView")}
      </button>
    </div>
  );
}

/** One log: its fields, its JSON readable, the logs around it, and the other logs of the same request. */
function LogDetail({
  log,
  onClose,
  onRequest,
  onSelect,
}: {
  log: LogEntry;
  onClose: () => void;
  onRequest: (id: string) => void;
  onSelect: (log: LogEntry) => void;
}) {
  const json = useMemo(() => extractJson(log.message), [log.message]);
  const [context, setContext] = useState(false);
  const around = useQuery({
    queryKey: ["log-context", log.id],
    enabled: context,
    queryFn: () =>
      api<LogPage>("/api/logs", {
        query: {
          serviceId: log.serviceId,
          from: new Date(Date.parse(log.timestamp) - CONTEXT_MS).toISOString(),
          to: new Date(Date.parse(log.timestamp) + CONTEXT_MS).toISOString(),
          size: 60,
        },
      }),
  });

  return (
    <aside className="card drawer" aria-label={t("logs.detailAria")}>
      <div className="row" style={{ marginBottom: 12 }}>
        <h2 style={{ margin: 0 }}>{t("logs.detail")}</h2>
        <span className="spacer" />
        <button className="link" onClick={onClose}>
          {t("common.close")}
        </button>
      </div>
      <dl className="detail">
        <dt>{t("common.date")}</dt>
        <dd className="mono">{formatDateTime(log.timestamp)}</dd>
        <dt>{t("logs.receivedAt")}</dt>
        <dd className="mono">{formatDateTime(log.receivedAt)}</dd>
        <dt>{t("common.service")}</dt>
        <dd>{log.serviceName}</dd>
        <dt>{t("common.level")}</dt>
        <dd>
          <span className={`badge ${log.level}`}>{log.level}</span>
        </dd>
        <dt>{t("logs.requestId")}</dt>
        <dd>
          {log.requestId ? (
            <button className="link mono" onClick={() => onRequest(log.requestId ?? "")}>
              {log.requestId}
            </button>
          ) : (
            "—"
          )}
        </dd>
        <dt>{t("logs.eventId")}</dt>
        <dd className="mono">{log.eventId}</dd>
        <dt>{t("common.message")}</dt>
        <dd>
          {json ? (
            <>
              {json.prefix && <div style={{ marginBottom: 6 }}>{json.prefix}</div>}
              <CopyBox value={JSON.stringify(json.value, null, 2)} multiline />
            </>
          ) : (
            <pre className="mono">{log.message}</pre>
          )}
        </dd>
      </dl>
      <div className="row" style={{ marginTop: 14 }}>
        <button onClick={() => setContext(!context)} aria-expanded={context}>
          {context ? t("logs.hideContext") : t("logs.showContext")}
        </button>
        {log.requestId && (
          <Link className="btn" to={`/logs?requestId=${encodeURIComponent(log.requestId)}&period=24h`}>
            {t("logs.sameRequest")}
          </Link>
        )}
        {log.requestId && (
          <Link className="btn" to={`/traces/${encodeURIComponent(log.requestId)}`}>
            {t("logs.viewTrace")}
          </Link>
        )}
        {log.errorGroupId && (
          <Link className="btn" to={`/errors/${log.errorGroupId}`}>
            {t("logs.viewError")}
          </Link>
        )}
      </div>
      {context && (
        <div className="log-context">
          <div className="meta">{t("logs.contextText", { service: log.serviceName })}</div>
          {around.isPending && <Skeleton height={80} />}
          {around.data && (
            <ol className="context-list">
              {[...around.data.items].reverse().map((item) => (
                <li key={item.id} className={item.id === log.id ? "current" : ""}>
                  <button className="context-line" onClick={() => onSelect(item)}>
                    <span className="mono">{formatTime(item.timestamp, true)}</span>
                    <span className={`badge ${item.level}`}>{item.level}</span>
                    <span className="context-message">{item.message}</span>
                  </button>
                </li>
              ))}
            </ol>
          )}
        </div>
      )}
    </aside>
  );
}
