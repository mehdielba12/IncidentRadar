import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Bar, BarChart, CartesianGrid, Cell, Pie, PieChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { api } from "../api/client";
import type { IncidentStats as Stats } from "../api/types";
import { t } from "../i18n";
import { formatCount, formatDay, formatDuration } from "../lib/format";
import { useAnimatedNumber } from "../lib/hooks";
import { ruleName } from "../lib/incident";
import { EmptyState } from "./EmptyState";
import { Skeleton } from "./Feedback";

const RANGES = [7, 30, 90] as const;
const RULE_COLORS = ["var(--chart-2)", "var(--chart-1)", "var(--chart-3)", "var(--warn)", "var(--muted)"];
const tooltipStyle = {
  background: "var(--surface)",
  border: "1px solid var(--border)",
  borderRadius: 10,
  boxShadow: "var(--shadow-lg)",
};

/**
 * The organization's incidents at a glance: how many per day, how fast they are handled (MTTA, MTTR), which services
 * and which rules produce them. Clicking a service filters the list below.
 */
export default function IncidentStats({ onService }: { onService: (serviceId: number) => void }) {
  const [days, setDays] = useState<(typeof RANGES)[number]>(30);
  const stats = useQuery({
    queryKey: ["incident-stats", days],
    queryFn: () => api<Stats>("/api/incidents/stats", { query: { days } }),
  });

  return (
    <section className="card stats-panel" aria-labelledby="stats-title">
      <div className="row" style={{ marginBottom: 12 }}>
        <h2 id="stats-title" style={{ margin: 0 }}>
          {t("stats.title")}
        </h2>
        <span className="spacer" />
        <div className="segmented" role="group" aria-label={t("common.period")}>
          {RANGES.map((d) => (
            <button key={d} aria-pressed={d === days} onClick={() => setDays(d)}>
              {t("stats.days", { count: d })}
            </button>
          ))}
        </div>
      </div>
      {stats.isError && <div className="error-box">{stats.error.message}</div>}
      {stats.isPending && <Skeleton height={260} />}
      {stats.data && stats.data.opened === 0 && (
        <EmptyState kind="quiet" title={t("stats.none", { count: days })} compact />
      )}
      {stats.data && stats.data.opened > 0 && <StatsBody stats={stats.data} onService={onService} />}
    </section>
  );
}

function Figure({ label, value, format, hint }: { label: string; value: number | null; format: (v: number) => string; hint?: string }) {
  const shown = useAnimatedNumber(value ?? 0);
  return (
    <div className="stat-figure">
      <div className="kpi-label">{label}</div>
      <div className="stat-figure-value">{value === null ? "—" : format(shown)}</div>
      {hint && <div className="meta">{hint}</div>}
    </div>
  );
}

function StatsBody({ stats, onService }: { stats: Stats; onService: (serviceId: number) => void }) {
  const perDay = stats.perDay.map((d) => ({ ...d, t: Date.parse(d.day) }));
  const maxService = Math.max(1, ...stats.byService.map((s) => s.incidents));
  const rules = stats.byRule.map((r) => ({ name: ruleName(r.ruleType), value: r.incidents }));
  const count = (v: number) => formatCount(Math.round(v));
  const duration = (v: number) => formatDuration(v);

  return (
    <div className="stats-grid">
      <div className="stat-figures">
        <Figure label={t("stats.opened")} value={stats.opened} format={count} />
        <Figure label={t("stats.resolved")} value={stats.resolved} format={count} hint={t("stats.stillOpen", { count: stats.stillOpen })} />
        <Figure label={t("stats.mtta")} value={stats.mttaSeconds} format={duration} hint={t("stats.mttaHint")} />
        <Figure label={t("stats.mttr")} value={stats.mttrSeconds} format={duration} hint={t("stats.mttrHint")} />
      </div>

      <div className="stats-chart">
        <div className="chart-title">
          <span className="meta">{t("stats.perDay")}</span>
        </div>
        <ResponsiveContainer width="100%" height={190}>
          <BarChart data={perDay} margin={{ top: 4, right: 4, bottom: 0, left: -12 }}>
            <CartesianGrid stroke="var(--chart-grid)" vertical={false} />
            <XAxis
              dataKey="t"
              type="category"
              tickFormatter={(v: number) => formatDay(v)}
              stroke="var(--muted)"
              fontSize={11}
              tickLine={false}
              axisLine={false}
              minTickGap={18}
            />
            <YAxis allowDecimals={false} stroke="var(--muted)" fontSize={11} tickLine={false} axisLine={false} width={36} />
            <Tooltip
              labelFormatter={(v) => formatDay(Number(v))}
              contentStyle={tooltipStyle}
              cursor={{ fill: "var(--surface-2)" }}
            />
            <Bar dataKey="critical" name={t("severity.CRITICAL")} stackId="s" fill="var(--chart-2)" isAnimationActive={false} />
            <Bar
              dataKey="warning"
              name={t("severity.WARNING")}
              stackId="s"
              fill="var(--warn)"
              radius={[3, 3, 0, 0]}
              isAnimationActive={false}
            />
          </BarChart>
        </ResponsiveContainer>
      </div>

      <div>
        <div className="meta" style={{ marginBottom: 8 }}>
          {t("stats.byService")}
        </div>
        <ul className="hbars">
          {stats.byService.map((s) => (
            <li key={s.serviceId}>
              <button className="hbar" onClick={() => onService(s.serviceId)} title={t("stats.filterService", { service: s.serviceName })}>
                <span className="hbar-label">{s.serviceName}</span>
                <span className="hbar-track">
                  <span className="hbar-fill" style={{ width: `${(s.incidents / maxService) * 100}%` }} />
                </span>
                <span className="hbar-value">{formatCount(s.incidents)}</span>
              </button>
            </li>
          ))}
        </ul>
      </div>

      <div>
        <div className="meta" style={{ marginBottom: 4 }}>
          {t("stats.byRule")}
        </div>
        <div className="donut">
          <ResponsiveContainer width="100%" height={150}>
            <PieChart>
              <Pie data={rules} dataKey="value" nameKey="name" innerRadius={44} outerRadius={66} paddingAngle={2} isAnimationActive={false}>
                {rules.map((r, i) => (
                  <Cell key={r.name} fill={RULE_COLORS[i % RULE_COLORS.length]} stroke="var(--surface)" />
                ))}
              </Pie>
              <Tooltip contentStyle={tooltipStyle} />
            </PieChart>
          </ResponsiveContainer>
          <ul className="legend">
            {rules.map((r, i) => (
              <li key={r.name}>
                <span className="legend-dot" style={{ background: RULE_COLORS[i % RULE_COLORS.length] }} />
                {r.name} <strong>{formatCount(r.value)}</strong>
              </li>
            ))}
          </ul>
        </div>
      </div>
    </div>
  );
}
