import type { UptimePoint } from "../api/types";
import { formatMs } from "../lib/format";

/** The latest results as bars: height = response time, red = failed. */
export default function LatencyStrip({ points, label }: { points: UptimePoint[]; label: string }) {
  const max = Math.max(1, ...points.map((p) => p.latencyMs ?? 0));
  const slots = 30;
  const width = 100 / slots;
  const offset = slots - points.length;
  return (
    <svg className="latency-strip" viewBox="0 0 100 28" preserveAspectRatio="none" role="img" aria-label={label}>
      {points.map((p, i) => {
        const height = p.ok ? Math.max(2, ((p.latencyMs ?? 0) / max) * 26) : 26;
        return (
          <rect
            key={p.time}
            x={(offset + i) * width + width * 0.15}
            y={28 - height}
            width={width * 0.7}
            height={height}
            rx={0.8}
            className={p.ok ? "ok" : "failed"}
          >
            <title>{p.ok ? formatMs(p.latencyMs) : (p.error ?? "")}</title>
          </rect>
        );
      })}
    </svg>
  );
}
