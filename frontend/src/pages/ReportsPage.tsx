import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useParams } from "react-router";
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { api } from "../api/client";
import type { ReportList, StoredReport, WeeklyReport } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { EmptyState } from "../components/EmptyState";
import { Skeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatCount, formatDateTime, formatDay, formatDuration, formatPercent } from "../lib/format";
import { toast } from "../lib/toast";

const tooltipStyle = { background: "var(--surface)", border: "1px solid var(--border)", borderRadius: 10, boxShadow: "var(--shadow-lg)" };

/** "13 → 19 oct." */
function weekLabel(start: string): string {
  const from = Date.parse(start);
  return `${formatDay(from)} → ${formatDay(from + 6 * 86_400_000)}`;
}

/** Weekly reports: the list of weeks, and one week's figures with its summary. */
export default function ReportsPage() {
  const { user } = useAuth();
  const isAdmin = user?.role === "ADMIN";
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: ["reports"], queryFn: () => api<ReportList>("/api/reports") });
  const selected = useParams().week ?? list.data?.reports[0]?.weekStart ?? list.data?.lastWeek;

  const toggle = useMutation({
    mutationFn: (enabled: boolean) => api<{ enabled: boolean }>("/api/reports/settings", { method: "PUT", body: { enabled } }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      void queryClient.invalidateQueries({ queryKey: ["reports"] });
    },
  });

  const weeks = list.data
    ? [
        ...(list.data.reports.some((r) => r.weekStart === list.data.lastWeek) ? [] : [list.data.lastWeek]),
        ...list.data.reports.map((r) => r.weekStart),
      ]
    : [];

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.reports")}</h1>
          <div className="meta">{t("reports.subtitle")}</div>
        </div>
        {isAdmin && list.data && (
          <label className="row" style={{ color: "var(--text)" }}>
            <input
              type="checkbox"
              checked={list.data.enabled}
              disabled={toggle.isPending}
              onChange={(e) => toggle.mutate(e.target.checked)}
            />
            {t("reports.emailEveryMonday")}
          </label>
        )}
      </div>
      {list.isError && <div className="error-box">{list.error.message}</div>}
      {list.isPending && <Skeleton height={300} />}
      {list.data && (
        <div className="reports-layout">
          <nav className="card report-weeks" aria-label={t("reports.weeks")}>
            {weeks.map((w) => {
              const stored = list.data.reports.find((r) => r.weekStart === w);
              return (
                <button
                  key={w}
                  className={`report-week${w === selected ? " active" : ""}`}
                  aria-current={w === selected ? "page" : undefined}
                  onClick={() => navigate(`/reports/${w}`)}
                >
                  <strong>{weekLabel(w)}</strong>
                  <span className="meta">
                    {stored
                      ? stored.sentAt
                        ? t("reports.sentOn", { date: formatDateTime(stored.sentAt) })
                        : t("reports.stored")
                      : t("reports.notGenerated")}
                  </span>
                </button>
              );
            })}
          </nav>
          {selected && <ReportView week={selected} isAdmin={isAdmin} />}
        </div>
      )}
    </>
  );
}

function ReportView({ week, isAdmin }: { week: string; isAdmin: boolean }) {
  const queryClient = useQueryClient();
  const report = useQuery({ queryKey: ["report", week], queryFn: () => api<StoredReport>(`/api/reports/${week}`) });
  const send = useMutation({
    mutationFn: () => api<{ report: StoredReport; recipients: string[] }>(`/api/reports/${week}/send`, { method: "POST" }),
    onSuccess: (result) => {
      if (result.recipients.length) toast.success(t("reports.sent", { to: result.recipients.join(", ") }));
      else toast.info(t("reports.generatedNotSent"));
      queryClient.setQueryData(["report", week], result.report);
      void queryClient.invalidateQueries({ queryKey: ["reports"] });
    },
    onError: (e) => toast.error(e.message),
  });

  if (report.isError) return <div className="error-box">{report.error.message}</div>;
  if (!report.data) return <Skeleton height={400} />;
  const r = report.data.data;
  return (
    <div className="grid report-view" style={{ alignContent: "start" }}>
      <div className="card report-summary">
        <div className="row">
          <h2 style={{ margin: 0 }}>{t("reports.weekOf", { week: weekLabel(week) })}</h2>
          <span className="spacer" />
          {report.data.preview && <span className="badge neutral plain">{t("reports.preview")}</span>}
          {report.data.summaryModel && <span className="badge neutral plain">{t("reports.aiSummary")}</span>}
          {isAdmin && (
            <button className="primary" disabled={send.isPending} onClick={() => send.mutate()}>
              {report.data.preview ? t("reports.generateAndSend") : t("reports.sendAgain")}
            </button>
          )}
        </div>
        <p className="report-summary-text">{report.data.summary}</p>
        {report.data.preview && <p className="meta" style={{ margin: 0 }}>{t("reports.previewHint")}</p>}
      </div>

      <div className="kpis">
        <Kpi label={t("reports.incidents")} value={formatCount(r.incidents.opened)} delta={r.incidents.opened - r.previous.opened} lowerIsBetter />
        <Kpi label={t("reports.critical")} value={formatCount(r.incidents.critical)} delta={r.incidents.critical - r.previous.critical} lowerIsBetter />
        <Kpi
          label={t("reports.mtta")}
          value={r.incidents.mttaSeconds === null ? "—" : formatDuration(r.incidents.mttaSeconds)}
          hint={t("reports.before", { value: r.previous.mttaSeconds === null ? "—" : formatDuration(r.previous.mttaSeconds) })}
        />
        <Kpi
          label={t("reports.mttr")}
          value={r.incidents.mttrSeconds === null ? "—" : formatDuration(r.incidents.mttrSeconds)}
          hint={t("reports.before", { value: r.previous.mttrSeconds === null ? "—" : formatDuration(r.previous.mttrSeconds) })}
        />
        <Kpi label={t("reports.requests")} value={formatCount(r.traffic.requests)} hint={t("reports.errorRate", { rate: formatPercent(r.traffic.errorRate) })} />
        <Kpi label={t("reports.deployments")} value={formatCount(r.deployments)} />
      </div>

      <div className="grid charts-grid">
        <div className="card">
          <h3 className="report-h">{t("reports.perDay")}</h3>
          {r.incidents.opened === 0 ? (
            <EmptyState compact kind="quiet" title={t("reports.noIncident")} />
          ) : (
            <div style={{ height: 200 }}>
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={r.perDay.map((d) => ({ ...d, t: Date.parse(d.day) }))} margin={{ top: 4, right: 4, left: -20, bottom: 0 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="var(--chart-grid)" vertical={false} />
                  <XAxis dataKey="t" tickFormatter={(v: number) => formatDay(v)} stroke="var(--muted)" fontSize={11} tickLine={false} />
                  <YAxis allowDecimals={false} stroke="var(--muted)" fontSize={11} tickLine={false} axisLine={false} />
                  <Tooltip contentStyle={tooltipStyle} labelFormatter={(v) => formatDay(Number(v))} />
                  <Bar dataKey="critical" stackId="a" fill="var(--chart-2)" name={t("reports.critical")} isAnimationActive={false} />
                  <Bar dataKey="warning" stackId="a" fill="var(--warn)" name={t("reports.warning")} radius={[3, 3, 0, 0]} isAnimationActive={false} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>
        <div className="card">
          <h3 className="report-h">{t("reports.topServices")}</h3>
          <Bars items={r.topServices} />
          {r.byRule.length > 0 && (
            <>
              <h3 className="report-h" style={{ marginTop: 14 }}>
                {t("reports.byRule")}
              </h3>
              <Bars items={r.byRule} />
            </>
          )}
        </div>
      </div>

      <div className="grid charts-grid">
        <Section title={t("reports.longest")} empty={r.longest.length === 0}>
          <ul className="report-list">
            {r.longest.map((l) => (
              <li key={l.id}>
                <Link to={`/incidents/${l.id}`}>
                  #{l.id} {l.title}
                </Link>
                <span className="meta">
                  {formatDuration(l.durationSeconds)}
                  {!l.resolved && ` · ${t("reports.ongoing")}`}
                </span>
              </li>
            ))}
          </ul>
        </Section>
        <Section
          title={t("reports.errors")}
          hint={t("reports.errorsHint", { count: r.errors.newGroups, regressions: r.errors.regressions })}
          empty={r.errors.top.length === 0}
        >
          <ul className="report-list">
            {r.errors.top.map((e) => (
              <li key={e.id}>
                <Link to={`/errors/${e.id}`}>{e.title}</Link>
                <span className="meta">
                  {e.service} · {t("errors.count", { count: e.occurrences })}
                  {e.isNew && ` · ${t("errors.new")}`}
                </span>
              </li>
            ))}
          </ul>
        </Section>
        <Section title={t("reports.uptime")} empty={r.uptime.length === 0}>
          <ul className="report-list">
            {r.uptime.map((u) => (
              <li key={u.name}>
                <span>{u.name}</span>
                <span className={u.availability !== null && u.availability < 0.99 ? "report-bad" : "meta"}>
                  {formatPercent(u.availability)}
                  {u.failures > 0 && ` · ${t("reports.failures", { count: u.failures })}`}
                </span>
              </li>
            ))}
          </ul>
        </Section>
        <Section title={t("reports.slos")} empty={r.slos.length === 0}>
          <ul className="report-list">
            {r.slos.map((s) => (
              <li key={s.service}>
                <span>
                  {s.service} <span className="meta">({formatPercent(s.objective)})</span>
                </span>
                <span className={s.budgetRemaining !== null && s.budgetRemaining < 0 ? "report-bad" : "meta"}>
                  {formatPercent(s.availability)} · {t("reports.budget", { value: formatPercent(s.budgetRemaining) })}
                </span>
              </li>
            ))}
          </ul>
        </Section>
      </div>
      {report.data.sentAt && (
        <p className="meta">{t("reports.sentTo", { date: formatDateTime(report.data.sentAt), to: report.data.recipients })}</p>
      )}
    </div>
  );
}

function Kpi(props: { label: string; value: string; delta?: number; lowerIsBetter?: boolean; hint?: string }) {
  const { delta } = props;
  const tone = delta === undefined || delta === 0 ? "" : (delta > 0) === Boolean(props.lowerIsBetter) ? "worse" : "better";
  return (
    <div className="card kpi">
      <div className="kpi-label">{props.label}</div>
      <div className="kpi-value">{props.value}</div>
      {delta !== undefined && (
        <div className={`kpi-detail report-delta ${tone}`}>
          {delta === 0 ? t("reports.same") : t("reports.delta", { value: `${delta > 0 ? "+" : "−"}${Math.abs(delta)}` })}
        </div>
      )}
      {props.hint && <div className="kpi-detail">{props.hint}</div>}
    </div>
  );
}

function Bars({ items }: { items: WeeklyReport["topServices"] }) {
  if (items.length === 0) return <p className="meta">{t("reports.noIncident")}</p>;
  const max = Math.max(1, ...items.map((i) => i.count));
  return (
    <ul className="hbars">
      {items.map((i) => (
        <li key={i.name} className="hbar" style={{ cursor: "default" }}>
          <span className="hbar-label">{i.name}</span>
          <span className="hbar-track">
            <span className="hbar-fill" style={{ width: `${(i.count / max) * 100}%` }} />
          </span>
          <span className="hbar-value">{i.count}</span>
        </li>
      ))}
    </ul>
  );
}

function Section(props: { title: string; hint?: string; empty: boolean; children: React.ReactNode }) {
  return (
    <div className="card">
      <h3 className="report-h">{props.title}</h3>
      {props.hint && <div className="meta" style={{ marginBottom: 6 }}>{props.hint}</div>}
      {props.empty ? <p className="meta">{t("reports.nothing")}</p> : props.children}
    </div>
  );
}
