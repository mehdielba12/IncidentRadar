import { useId, useState } from "react";
import {
  Area,
  AreaChart,
  Bar,
  BarChart,
  CartesianGrid,
  ReferenceArea,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import type { Deployment } from "../api/types";
import { t } from "../i18n";
import { formatDateMinute, formatDay, formatTime } from "../lib/format";
import { midnights } from "../lib/period";
import { EmptyState } from "./EmptyState";
import { TOOLTIP_STYLE } from "../lib/chart";

export interface Point {
  t: number;
  [key: string]: number | null;
}

interface Props {
  title: string;
  subtitle?: string;
  data: Point[];
  dataKey: string;
  kind: "bar" | "line";
  color: string;
  format: (value: number | null) => string;
  deployments: Deployment[];
  threshold?: { value: number; label: string };
  /** Extra vertical markers, e.g. the first detection of an incident. */
  markers?: { x: number; label: string; color: string }[];
  /** latest value, shown large next to the title */
  current?: string;
  /** Charts with the same id show their tooltips and cursor at the same time. */
  syncId?: string;
  /** Called with the selected period when the user drags across the chart. */
  onZoom?: (from: number, to: number) => void;
  /** 0 is a measured value (availability), not "nothing happened" */
  zeroIsData?: boolean;
  /** fixed value axis, e.g. [0, 1] for a ratio */
  domain?: [number, number];
}

/** Time chart with deployments drawn as vertical markers (a time hint, not a proven cause). */
export default function MetricChart({
  title,
  subtitle,
  data,
  dataKey,
  kind,
  color,
  format,
  deployments,
  threshold,
  markers = [],
  current,
  syncId,
  onZoom,
  zeroIsData = false,
  domain,
}: Props) {
  const gradient = useId().replace(/:/g, "");
  const [selection, setSelection] = useState<{ start: number; end: number } | null>(null);
  const valueAt = (i: number) => data[i]?.[dataKey] ?? null;
  const isolated = (i: number) => valueAt(i) !== null && valueAt(i - 1) === null && valueAt(i + 1) === null;
  const hasValues = data.some((p) => p[dataKey] !== null && (zeroIsData || p[dataKey] !== 0));
  // Over more than a day and a half, the axis shows days; the tooltip keeps day and time.
  const span = data.length > 1 ? data[data.length - 1]!.t - data[0]!.t : 0;
  const byDay = span > 36 * 3600_000;
  const tick = (time: number) => (byDay ? formatDay(time) : formatTime(new Date(time).toISOString()));
  // Over days, one tick per local midnight: automatic ticks every 12 h would print each day twice.
  const ticks = byDay && data.length > 1 ? midnights(data[0]!.t, data[data.length - 1]!.t) : undefined;

  // Drag to zoom: the selected minutes become the dashboard's period.
  type ChartState = { activeLabel?: string | number } | null | undefined;
  const at = (state: ChartState) => (state?.activeLabel === undefined ? null : Number(state.activeLabel));
  const zoomHandlers = onZoom
    ? {
        onMouseDown: (state: ChartState) => {
          const x = at(state);
          if (x !== null) setSelection({ start: x, end: x });
        },
        onMouseMove: (state: ChartState) => {
          const x = at(state);
          if (selection && x !== null) setSelection({ ...selection, end: x });
        },
        onMouseUp: () => {
          if (selection && selection.start !== selection.end) {
            onZoom(Math.min(selection.start, selection.end), Math.max(selection.start, selection.end));
          }
          setSelection(null);
        },
        onMouseLeave: () => setSelection(null),
      }
    : {};

  const common = (
    <>
      <CartesianGrid stroke="var(--chart-grid)" vertical={false} />
      <XAxis
        dataKey="t"
        type="number"
        scale="time"
        domain={["dataMin", "dataMax"]}
        tickFormatter={tick}
        ticks={ticks}
        stroke="var(--muted)"
        fontSize={11}
        minTickGap={40}
        tickLine={false}
        axisLine={false}
      />
      <YAxis
        stroke="var(--muted)"
        fontSize={11}
        width={56}
        // All zeros would give recharts' default 0 to 4 (400 % for a rate): show up to twice the threshold instead.
        domain={domain ?? (threshold ? [0, (max: number) => (max > 0 ? max : threshold.value * 2)] : undefined)}
        tickFormatter={(v: number) => format(v)}
        tickLine={false}
        axisLine={false}
      />
      <Tooltip
        labelFormatter={(time) =>
          byDay ? formatDateMinute(new Date(Number(time)).toISOString()) : tick(Number(time))
        }
        formatter={(v) => [format(v === null || v === undefined ? null : Number(v)), title]}
        contentStyle={TOOLTIP_STYLE}
        cursor={{ stroke: "var(--muted)", strokeDasharray: "3 3", fill: "var(--surface-2)" }}
      />
      {deployments.map((d) => (
        <ReferenceLine
          key={d.id}
          x={Date.parse(d.timestamp)}
          stroke="var(--chart-3)"
          strokeDasharray="4 3"
          label={{ value: `v${d.version}`, position: "insideTopRight", fill: "var(--chart-3)", fontSize: 11 }}
        />
      ))}
      {markers.map((m) => (
        <ReferenceLine
          key={`${m.label}-${m.x}`}
          x={m.x}
          stroke={m.color}
          strokeWidth={2}
          label={{ value: m.label, position: "insideTopLeft", fill: m.color, fontSize: 11 }}
        />
      ))}
      {threshold && (
        <ReferenceLine
          y={threshold.value}
          stroke="var(--warn)"
          strokeDasharray="2 4"
          label={{ value: threshold.label, position: "insideBottomRight", fill: "var(--warn)", fontSize: 11 }}
        />
      )}
      {selection && selection.start !== selection.end && (
        <ReferenceArea x1={selection.start} x2={selection.end} fill="var(--primary)" fillOpacity={0.12} />
      )}
    </>
  );

  return (
    <div className={`card chart-card${onZoom ? " zoomable" : ""}`}>
      <div className="chart-title">
        <div>
          <h2 style={{ margin: 0 }}>{title}</h2>
          {subtitle && <span className="meta">{subtitle}</span>}
        </div>
        {current && <span className="chart-current">{current}</span>}
      </div>
      {!hasValues ? (
        <div className="chart-empty">
          <EmptyState kind="chart" title={t("chart.noData")} compact />
        </div>
      ) : (
        <ResponsiveContainer width="100%" height={220}>
          {kind === "bar" ? (
            <BarChart data={data} syncId={syncId} {...zoomHandlers}>
              {common}
              <Bar dataKey={dataKey} fill={color} radius={[3, 3, 0, 0]} isAnimationActive={false} />
            </BarChart>
          ) : (
            <AreaChart data={data} syncId={syncId} {...zoomHandlers}>
              <defs>
                <linearGradient id={gradient} x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stopColor={color} stopOpacity={0.28} />
                  <stop offset="100%" stopColor={color} stopOpacity={0} />
                </linearGradient>
              </defs>
              {common}
              <Area
                dataKey={dataKey}
                stroke={color}
                strokeWidth={2}
                fill={`url(#${gradient})`}
                // A line needs two neighbours: a value between two gaps is drawn as a dot, not lost.
                dot={(p: { index: number; cx?: number; cy?: number }) =>
                  isolated(p.index) && p.cx !== undefined && p.cy !== undefined ? (
                    <circle key={p.index} cx={p.cx} cy={p.cy} r={3} fill={color} />
                  ) : (
                    <g key={p.index} />
                  )
                }
                activeDot={{ r: 4 }}
                connectNulls={false}
                isAnimationActive={false}
              />
            </AreaChart>
          )}
        </ResponsiveContainer>
      )}
      {onZoom && hasValues && <div className="chart-hint">{t("chart.zoomHint")}</div>}
    </div>
  );
}

