import { CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import type { MetricSeries } from "../api/types";
import { t } from "../i18n";
import { formatMetric } from "../lib/business";
import { formatCompact, formatDateMinute, formatDay, formatTime } from "../lib/format";
import { midnights } from "../lib/period";

const tooltipStyle = { background: "var(--surface)", border: "1px solid var(--border)", borderRadius: 10, boxShadow: "var(--shadow-lg)" };

/** A business metric over its period, with the same period before drawn dashed behind it. */
export default function BusinessChart({ series, height = 300 }: { series: MetricSeries; height?: number }) {
  const long = series.hours > 36;
  const unit = series.metric.unit;
  const data = series.points.map((p) => ({ t: Date.parse(p.time), value: p.value, previous: p.previous }));
  return (
    <div style={{ height }}>
      <ResponsiveContainer width="100%" height="100%">
        <LineChart data={data} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
          <CartesianGrid strokeDasharray="3 3" stroke="var(--chart-grid)" vertical={false} />
          <XAxis
            dataKey="t"
            type="number"
            domain={["dataMin", "dataMax"]}
            tickFormatter={(v: number) => (long ? formatDay(v) : formatTime(new Date(v).toISOString()))}
            ticks={long && data.length > 1 ? midnights(data[0]!.t, data[data.length - 1]!.t) : undefined}
            stroke="var(--muted)"
            fontSize={11}
            tickLine={false}
          />
          <YAxis stroke="var(--muted)" fontSize={11} tickLine={false} axisLine={false} width={56} tickFormatter={formatCompact} />
          <Tooltip
            contentStyle={tooltipStyle}
            labelFormatter={(v) => formatDateMinute(new Date(Number(v)).toISOString())}
            formatter={(v) => formatMetric(typeof v === "number" ? v : null, unit)}
          />
          <Legend />
          <Line dataKey="previous" name={previousLabel(series)} stroke="var(--muted)" strokeDasharray="5 4" dot={false} isAnimationActive={false} connectNulls />
          <Line dataKey="value" name={t("business.current")} stroke="var(--chart-1)" strokeWidth={2} dot={false} isAnimationActive={false} connectNulls />
        </LineChart>
      </ResponsiveContainer>
    </div>
  );
}

/** "Day before" or "week before", whichever the series is compared with. */
export function previousLabel(series: MetricSeries): string {
  return series.previousOffsetHours === 24 ? t("business.dayBefore") : t("business.weekBefore");
}
