import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { CartesianGrid, Line, LineChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { api } from "../api/client";
import type { BudgetPoint, SloStatus } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { SkeletonCards } from "../components/Feedback";
import { EmptyState } from "../components/EmptyState";
import { t } from "../i18n";
import { formatDateTime, formatDay, formatDuration, formatNumber } from "../lib/format";
import { formatObjective } from "../lib/incident";
import { budgetLevel, describeBudget, exhaustionHours } from "../lib/slo";
import { toast } from "../lib/toast";

const OBJECTIVES = [0.99, 0.995, 0.999, 0.9995];
const WINDOWS = [7, 28, 30];

const percent = (v: number | null, digits = 1) => (v === null ? "—" : `${formatNumber(v * 100, digits)} %`);

export default function SloPage() {
  const { user } = useAuth();
  const isAdmin = user?.role === "ADMIN";
  const slos = useQuery({ queryKey: ["slos"], queryFn: () => api<SloStatus[]>("/api/slos"), refetchInterval: 60_000 });
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [editing, setEditing] = useState<number | null>(null);

  const all = slos.data ?? [];
  const withObjective = all.filter((s) => s.objective !== null);
  const without = all.filter((s) => s.objective === null);
  const selected = withObjective.find((s) => s.serviceId === selectedId) ?? withObjective[0];

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("slo.title")}</h1>
          <div className="meta">{t("slo.subtitle")}</div>
        </div>
      </div>

      {slos.isError && <div className="error-box">{t("slo.loadError", { error: slos.error.message })}</div>}
      {slos.isPending && <SkeletonCards count={3} height={200} />}
      {slos.isSuccess && withObjective.length === 0 && (
        <div className="card">
          <EmptyState kind="target" title={t("slo.none")} text={isAdmin ? t("slo.noneAdminText") : t("slo.noneViewerText")} />
        </div>
      )}

      <div className="grid slo-grid">
        {withObjective.map((s) => (
          <SloCard
            key={s.serviceId}
            slo={s}
            selected={s.serviceId === selected?.serviceId}
            onSelect={() => setSelectedId(s.serviceId)}
            onEdit={isAdmin ? () => setEditing(s.serviceId) : undefined}
          />
        ))}
      </div>

      {selected && <BudgetChart slo={selected} />}

      {editing !== null && (
        <SloForm slo={all.find((s) => s.serviceId === editing)!} onClose={() => setEditing(null)} />
      )}

      {without.length > 0 && (
        <div className="card" style={{ marginTop: 20 }}>
          <h2 style={{ marginTop: 0 }}>{t("slo.without")}</h2>
          <div className="row" style={{ flexWrap: "wrap" }}>
            {without.map((s) =>
              isAdmin ? (
                <button key={s.serviceId} onClick={() => setEditing(s.serviceId)}>
                  {t("slo.define", { service: s.serviceName })}
                </button>
              ) : (
                <span key={s.serviceId} className="badge nodata">
                  {s.serviceName}
                </span>
              ),
            )}
          </div>
        </div>
      )}
    </>
  );
}

function SloCard({
  slo,
  selected,
  onSelect,
  onEdit,
}: {
  slo: SloStatus;
  selected: boolean;
  onSelect: () => void;
  onEdit?: () => void;
}) {
  const level = budgetLevel(slo.budgetRemaining);
  const width = Math.max(0, Math.min(1, slo.budgetRemaining ?? 0)) * 100;
  const hours = exhaustionHours(slo);
  const burning = (slo.burnRateLastHour ?? 0) > 1;
  return (
    <div className={`card slo-card selectable ${selected ? "selected" : ""}`} data-testid={`slo-${slo.serviceName}`}>
      <div className="row" style={{ justifyContent: "space-between" }}>
        <button className="card-select" aria-pressed={selected} onClick={onSelect}>
          <strong>{slo.serviceName}</strong>
        </button>
        <span className="meta">{t("slo.objective", { objective: formatObjective(slo.objective), days: slo.windowDays })}</span>
      </div>
      <div className="slo-availability">
        <span className="slo-value">{percent(slo.availability, 3)}</span>
        <span className="meta">{t("slo.availability")}</span>
      </div>
      <div className="slo-budget-label row" style={{ justifyContent: "space-between" }}>
        <span>{t("slo.budgetRemaining")}</span>
        <span className={`badge ${level}`}>{percent(slo.budgetRemaining, 0)}</span>
      </div>
      <div className={`slo-bar ${level}`} aria-hidden="true">
        <div style={{ width: `${width}%` }} />
      </div>
      <div className="meta">{describeBudget(slo)}</div>
      <BudgetTrend serviceId={slo.serviceId} level={level} />
      <div className={burning ? "slo-burn burning" : "slo-burn"}>
        {t("slo.lastHour")}{" "}
        {slo.burnRateLastHour === null ? t("slo.noRequests") : t("slo.burn", { rate: formatNumber(slo.burnRateLastHour) })}
        {burning &&
          hours !== null &&
          (hours === 0 ? t("slo.exhausted") : t("slo.exhaustedIn", { duration: formatDuration(hours * 3600) }))}
      </div>
      {onEdit && (
        <button
          className="link"
          onClick={(e) => {
            e.stopPropagation();
            onEdit();
          }}
        >
          {t("slo.edit")}
        </button>
      )}
    </div>
  );
}

function BudgetChart({ slo }: { slo: SloStatus }) {
  const history = useQuery({
    queryKey: ["slo-budget", slo.serviceId],
    queryFn: () => api<BudgetPoint[]>(`/api/slos/${slo.serviceId}/budget`),
  });
  const data = (history.data ?? []).map((p) => ({
    t: Date.parse(p.time),
    budget: p.budgetRemaining === null ? null : p.budgetRemaining * 100,
  }));
  // Every 25 %, from a quarter below the lowest point (or 0) up to an untouched budget.
  const lowest = Math.min(0, ...data.map((d) => d.budget ?? 0));
  const yTicks: number[] = [];
  for (let v = Math.floor(lowest / 25) * 25; v <= 100; v += 25) yTicks.push(v);
  return (
    <div className="card" style={{ marginTop: 20 }}>
      <div className="row" style={{ justifyContent: "space-between" }}>
        <h2 style={{ margin: 0 }}>
          {slo.serviceName} <span className="meta">{t("slo.budgetOver", { days: slo.windowDays })}</span>
        </h2>
      </div>
      <div style={{ height: 240, marginTop: 12 }}>
        <ResponsiveContainer>
          <LineChart data={data} margin={{ top: 8, right: 16, bottom: 0, left: 0 }}>
            <CartesianGrid stroke="var(--chart-grid)" vertical={false} />
            <XAxis
              dataKey="t"
              type="number"
              domain={["dataMin", "dataMax"]}
              tickFormatter={formatDay}
              stroke="var(--muted)"
              fontSize={12}
            />
            <YAxis
              stroke="var(--muted)"
              fontSize={12}
              width={56}
              domain={[yTicks[0]!, 100]}
              ticks={yTicks}
              tickFormatter={(v: number) => `${formatNumber(v, 0)} %`}
            />
            <ReferenceLine y={0} stroke="var(--bad)" strokeDasharray="4 4" label={{ value: t("slo.missed"), fill: "var(--bad)", fontSize: 11, position: "insideBottomLeft" }} />
            <Tooltip
              labelFormatter={(time) => formatDateTime(new Date(Number(time)).toISOString())}
              formatter={(v) => [`${formatNumber(Number(v))} %`, t("slo.budgetTooltip")]}
            />
            <Line dataKey="budget" stroke="var(--chart-1)" dot={false} strokeWidth={2} connectNulls isAnimationActive={false} />
          </LineChart>
        </ResponsiveContainer>
      </div>
      <p className="meta" style={{ marginBottom: 0 }}>
        {t("slo.chartNote")}
      </p>
    </div>
  );
}

function SloForm({ slo, onClose }: { slo: SloStatus; onClose: () => void }) {
  const queryClient = useQueryClient();
  const [objective, setObjective] = useState(slo.objective ?? 0.995);
  const [windowDays, setWindowDays] = useState(slo.windowDays);
  const done = () => {
    void queryClient.invalidateQueries({ queryKey: ["slos"] });
    void queryClient.invalidateQueries({ queryKey: ["slo-budget", slo.serviceId] });
    toast.success(t("common.saved"));
    onClose();
  };
  const save = useMutation({
    mutationFn: () => api(`/api/slos/${slo.serviceId}`, { method: "PUT", body: { objective, windowDays } }),
    onSuccess: done,
  });
  const remove = useMutation({
    mutationFn: () => api(`/api/slos/${slo.serviceId}`, { method: "DELETE" }),
    onSuccess: done,
  });
  return (
    <div className="card" style={{ marginTop: 20 }}>
      <h2 style={{ marginTop: 0 }}>{t("slo.objectiveOf", { service: slo.serviceName })}</h2>
      <div className="row" style={{ flexWrap: "wrap", alignItems: "end" }}>
        <label>
          {t("slo.objectiveLabel")}
          <select aria-label={t("slo.objectiveLabel")} value={objective} onChange={(e) => setObjective(Number(e.target.value))}>
            {OBJECTIVES.map((o) => (
              <option key={o} value={o}>
                {formatObjective(o)}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("slo.window")}
          <select aria-label={t("slo.window")} value={windowDays} onChange={(e) => setWindowDays(Number(e.target.value))}>
            {WINDOWS.map((d) => (
              <option key={d} value={d}>
                {t("slo.days", { count: d })}
              </option>
            ))}
          </select>
        </label>
        <button className="primary" disabled={save.isPending} onClick={() => save.mutate()}>
          {t("common.save")}
        </button>
        {slo.objective !== null && (
          <button className="danger" disabled={remove.isPending} onClick={() => remove.mutate()}>
            {t("slo.remove")}
          </button>
        )}
        <button className="link" onClick={onClose}>
          {t("common.cancel")}
        </button>
      </div>
      <p className="meta" style={{ marginBottom: 0 }}>
        {t("slo.explain", {
          objective: formatObjective(objective),
          days: windowDays,
          allowed: formatObjective(1 - objective),
          downtime: formatDuration((1 - objective) * windowDays * 86_400),
        })}
      </p>
      {(save.isError || remove.isError) && <div className="error-box">{(save.error ?? remove.error)?.message}</div>}
    </div>
  );
}

/** The remaining budget over the window, in a few pixels: is it steady, or falling fast? */
function BudgetTrend({ serviceId, level }: { serviceId: number; level: string }) {
  const history = useQuery({
    queryKey: ["slo-budget", serviceId],
    queryFn: () => api<BudgetPoint[]>(`/api/slos/${serviceId}/budget`),
  });
  const points = (history.data ?? []).filter((p) => p.budgetRemaining !== null);
  if (points.length < 2) return null;
  // From -50 % (missed) to 100 % (untouched): the zero line is the objective.
  const y = (v: number) => 4 + (1 - (Math.max(-0.5, Math.min(1, v)) + 0.5) / 1.5) * 36;
  const path = points
    .map((p, i) => `${((i / (points.length - 1)) * 100).toFixed(2)},${y(p.budgetRemaining!).toFixed(2)}`)
    .join(" ");
  return (
    <svg className={`budget-trend ${level}`} viewBox="0 0 100 44" preserveAspectRatio="none" role="img" aria-label={t("slo.trend")}>
      <line x1="0" x2="100" y1={y(0)} y2={y(0)} className="budget-zero" />
      <polygon points={`0,44 ${path} 100,44`} className="budget-area" />
      <polyline points={path} className="budget-line" />
    </svg>
  );
}
