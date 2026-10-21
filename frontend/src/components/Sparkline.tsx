import { ERROR_RATE_THRESHOLD } from "../lib/health";

const BARS = 30;

/** Sums the series into at most `size` bars; each bar keeps its worst error rate. */
export function downsample(requests: number[], errorRates: (number | null)[], size = BARS) {
  if (requests.length <= size) return requests.map((r, i) => ({ requests: r, errorRate: errorRates[i] ?? null }));
  const step = requests.length / size;
  return Array.from({ length: size }, (_, i) => {
    const from = Math.floor(i * step);
    const to = Math.floor((i + 1) * step);
    let total = 0;
    let worst: number | null = null;
    for (let j = from; j < to; j++) {
      total += requests[j] ?? 0;
      const rate = errorRates[j];
      if (rate !== null && rate !== undefined) worst = Math.max(worst ?? 0, rate);
    }
    return { requests: total, errorRate: worst };
  });
}

/** Traffic over the period in a few pixels: bar height is volume, red bars had a high 5xx rate. */
export default function Sparkline({ requests, errorRates, label }: { requests: number[]; errorRates: (number | null)[]; label: string }) {
  const bars = downsample(requests, errorRates);
  const max = Math.max(1, ...bars.map((b) => b.requests));
  const width = 100 / Math.max(bars.length, 1);
  return (
    <svg className="sparkline" viewBox="0 0 100 28" preserveAspectRatio="none" role="img" aria-label={label}>
      {bars.map((bar, i) => {
        const height = bar.requests === 0 ? 0.6 : Math.max(2, (bar.requests / max) * 26);
        const bad = (bar.errorRate ?? 0) > ERROR_RATE_THRESHOLD;
        return (
          <rect
            key={i}
            x={i * width + width * 0.15}
            y={28 - height}
            width={width * 0.7}
            height={height}
            rx={0.8}
            className={bar.requests === 0 ? "spark-empty" : bad ? "spark-bad" : "spark-ok"}
          />
        );
      })}
    </svg>
  );
}
