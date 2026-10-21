import type { BusinessMetric } from "../api/types";
import { locale, t } from "../i18n";

/** The label set by the team, else the metric's name. */
export function metricLabel(m: Pick<BusinessMetric, "label" | "name">): string {
  return m.label || m.name;
}

/** "1 234", "12,5 MAD", "—". */
export function formatMetric(value: number | null | undefined, unit = ""): string {
  if (value === null || value === undefined) return t("common.none");
  const digits = Math.abs(value) < 10 && value % 1 !== 0 ? 2 : Math.abs(value) < 100 && value % 1 !== 0 ? 1 : 0;
  const text = value.toLocaleString(locale(), { maximumFractionDigits: digits });
  return unit ? `${text} ${unit}` : text;
}

/** Relative change against a baseline: -0.8 for a drop of 80 %; null without a usable baseline. */
export function metricChange(current: number | null, baseline: number | null): number | null {
  if (current === null || baseline === null || baseline === 0) return null;
  return current / baseline - 1;
}
