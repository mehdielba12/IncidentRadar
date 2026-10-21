/** Occurrences per hour as small bars (the busiest hour is full height). */
export default function ErrorBars({ counts, label }: { counts: number[]; label: string }) {
  const max = Math.max(1, ...counts);
  const width = 100 / Math.max(counts.length, 1);
  return (
    <svg className="error-bars" viewBox="0 0 100 28" preserveAspectRatio="none" role="img" aria-label={label}>
      {counts.map((count, i) => {
        const height = count === 0 ? 0.8 : Math.max(2.5, (count / max) * 26);
        return (
          <rect
            key={i}
            x={i * width + width * 0.15}
            y={28 - height}
            width={width * 0.7}
            height={height}
            rx={0.6}
            className={count === 0 ? "empty" : ""}
          />
        );
      })}
    </svg>
  );
}
