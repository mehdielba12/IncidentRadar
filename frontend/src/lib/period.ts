import { t } from "../i18n";

export const PERIODS = [
  { id: "15m", ms: 15 * 60_000 },
  { id: "1h", ms: 60 * 60_000 },
  { id: "6h", ms: 6 * 60 * 60_000 },
  { id: "24h", ms: 24 * 60 * 60_000 },
  { id: "7d", ms: 7 * 24 * 60 * 60_000 },
] as const;

export type PeriodId = (typeof PERIODS)[number]["id"];

export function periodLabel(id: PeriodId): string {
  return t(`period.${id}` as const);
}

/** The [from, to) range ending now, as ISO strings for the API. */
export function rangeOf(period: PeriodId, now: number = Date.now()): { from: string; to: string } {
  const p = PERIODS.find((x) => x.id === period) ?? PERIODS[1];
  return { from: new Date(now - p.ms).toISOString(), to: new Date(now).toISOString() };
}
