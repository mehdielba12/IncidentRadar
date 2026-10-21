import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Bar, BarChart, CartesianGrid, ReferenceArea, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { api } from "../api/client";
import type { LogHistogram as Histogram } from "../api/types";
import { t } from "../i18n";
import { formatCount, formatTime } from "../lib/format";
import { Skeleton } from "./Feedback";

const LEVELS = [
  { key: "error", color: "var(--chart-2)" },
  { key: "warn", color: "var(--warn)" },
  { key: "info", color: "var(--chart-1)" },
  { key: "debug", color: "var(--muted)" },
  { key: "trace", color: "var(--border-strong)" },
] as const;

type Query = Record<string, string | number | undefined>;

/**
 * Log volume over the period, stacked by level, above the search results (like Kibana's Discover). Clicking a bar
 * or dragging across bars narrows the search to that time; the level filter does not apply here.
 */
export default function LogHistogram({
  cacheKey,
  query,
  onRange,
}: {
  cacheKey: unknown[];
  query: () => Query;
  onRange: (from: number, to: number) => void;
}) {
  const histogram = useQuery({
    queryKey: ["log-histogram", ...cacheKey],
    queryFn: () => api<Histogram>("/api/logs/histogram", { query: query() }),
  });
  const [drag, setDrag] = useState<{ start: number; end: number } | null>(null);

  if (histogram.isPending) return <Skeleton height={130} style={{ marginBottom: 14 }} />;
  if (!histogram.data) return null;
  const step = histogram.data.bucketSeconds * 1000;
  const data = histogram.data.buckets.map((b) => ({ ...b, t: Date.parse(b.time) }));
  const total = data.reduce((sum, b) => sum + b.error + b.warn + b.info + b.debug + b.trace, 0);
  if (total === 0) return null;

  type State = { activeLabel?: string | number } | null | undefined;
  const at = (state: State) => (state?.activeLabel === undefined ? null : Number(state.activeLabel));

  return (
    <div className="card log-histogram">
      <div className="row" style={{ marginBottom: 4 }}>
        <span className="meta">{t("logs.histogram", { count: total })}</span>
        <span className="spacer" />
        <ul className="legend inline">
          {LEVELS.map((l) => (
            <li key={l.key}>
              <span className="legend-dot" style={{ background: l.color }} />
              {l.key.toUpperCase()}
            </li>
          ))}
        </ul>
      </div>
      <ResponsiveContainer width="100%" height={110}>
        <BarChart
          data={data}
          margin={{ top: 4, right: 4, bottom: 0, left: -16 }}
          barCategoryGap={1}
          onMouseDown={(s: State) => {
            const x = at(s);
            if (x !== null) setDrag({ start: x, end: x });
          }}
          onMouseMove={(s: State) => {
            const x = at(s);
            if (drag && x !== null) setDrag({ ...drag, end: x });
          }}
          onMouseUp={() => {
            if (drag) onRange(Math.min(drag.start, drag.end), Math.max(drag.start, drag.end) + step);
            setDrag(null);
          }}
          onMouseLeave={() => setDrag(null)}
          style={{ cursor: "crosshair" }}
        >
          <CartesianGrid stroke="var(--chart-grid)" vertical={false} />
          <XAxis
            dataKey="t"
            tickFormatter={(v: number) => formatTime(new Date(v).toISOString())}
            stroke="var(--muted)"
            fontSize={10}
            tickLine={false}
            axisLine={false}
            minTickGap={40}
          />
          <YAxis allowDecimals={false} stroke="var(--muted)" fontSize={10} tickLine={false} axisLine={false} width={40} />
          <Tooltip
            labelFormatter={(v) => formatTime(new Date(Number(v)).toISOString())}
            formatter={(v, name) => [formatCount(Number(v)), String(name).toUpperCase()]}
            contentStyle={{ background: "var(--surface)", border: "1px solid var(--border)", borderRadius: 10 }}
            cursor={{ fill: "var(--surface-2)" }}
          />
          {LEVELS.map((l) => (
            <Bar key={l.key} dataKey={l.key} stackId="levels" fill={l.color} isAnimationActive={false} />
          ))}
          {drag && drag.start !== drag.end && (
            <ReferenceArea x1={drag.start} x2={drag.end} fill="var(--primary)" fillOpacity={0.12} />
          )}
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}
